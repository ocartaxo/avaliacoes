package br.com.kofood.avaliacoes.messaging

import br.com.kofood.avaliacoes.service.ReviewPromptService
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.awspring.cloud.sqs.annotation.SqsListener
import io.awspring.cloud.sqs.listener.SqsHeaders
import io.awspring.cloud.sqs.listener.acknowledgement.Acknowledgement
import org.slf4j.LoggerFactory
import org.springframework.messaging.handler.annotation.Header
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.sqs.SqsAsyncClient
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest
import software.amazon.awssdk.services.sqs.model.Message
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName
import java.math.BigDecimal
import java.util.UUID

data class IncomingPaymentPayload(
    val paymentId: Long,
    val orderId: Long,
    val customerName: String,
    val amount: BigDecimal,
    val status: String
)

@Component
class ReviewPaymentEventsSqsConsumer(
    private val reviewPromptService: ReviewPromptService,
    private val objectMapper: ObjectMapper,
    private val sqsAsyncClient: SqsAsyncClient,
    private val backoffStrategy: ExponentialBackoffVisibilityStrategy,
    private val properties: KofoodReviewsProperties
) {
    private val log = LoggerFactory.getLogger(ReviewPaymentEventsSqsConsumer::class.java)

    @SqsListener(
        value = ["\${kofood.messaging.reviews-payment-events-queue}"],
        factory = "manualAckSqsListenerContainerFactory"
    )
    fun onSqsMessage(
        rawBody: String,
        acknowledgement: Acknowledgement,
        @Header(SqsHeaders.SQS_SOURCE_DATA_HEADER) sqsMessage: Message,
        @Header(name = SqsHeaders.SQS_QUEUE_URL_HEADER, required = false) queueUrlHeader: String?
    ) {
        val receiveCount = sqsMessage.attributes()[MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT]
            ?.toIntOrNull() ?: 1
        val resolvedQueueUrl = queueUrlHeader?.takeIf { it.isNotBlank() }
            ?: properties.messaging.reviewsPaymentEventsQueueUrl

        processMessage(
            rawBody = rawBody,
            receiptHandle = sqsMessage.receiptHandle(),
            queueUrl = resolvedQueueUrl,
            approximateReceiveCount = receiveCount,
            acknowledge = { acknowledgement.acknowledge() }
        )
    }

    fun processMessage(
        rawBody: String,
        receiptHandle: String,
        queueUrl: String,
        approximateReceiveCount: Int,
        acknowledge: () -> Unit
    ) {
        try {
            val envelopeNode = parseAndUnwrapEnvelope(rawBody)
            val eventId = parseUuidField(envelopeNode, "eventId")
            val eventType = envelopeNode.path("eventType").asText("").takeIf { it.isNotBlank() }
                ?: throw NonRetryableConsumerException("Campo obrigatório 'eventType' ausente no evento SQS.")

            if (eventType != "PAYMENT_CONFIRMED") {
                reviewPromptService.recordIgnoredEventIdempotently(eventId, eventType)
                acknowledge()
                return
            }

            val payloadNode = envelopeNode.get("payload")
                ?: throw NonRetryableConsumerException("Campo obrigatório 'payload' ausente em PAYMENT_CONFIRMED.")
            val payload = try {
                objectMapper.treeToValue(payloadNode, IncomingPaymentPayload::class.java)
            } catch (ex: JsonProcessingException) {
                throw NonRetryableConsumerException("Payload inválido em PAYMENT_CONFIRMED: ${ex.message}", ex)
            }

            if (payload.orderId <= 0 || payload.paymentId <= 0) {
                throw NonRetryableConsumerException("IDs inválidos (orderId=${payload.orderId}, paymentId=${payload.paymentId}).")
            }

            reviewPromptService.registerReviewPromptIdempotently(
                eventId = eventId,
                eventType = eventType,
                orderId = payload.orderId,
                paymentId = payload.paymentId,
                customerName = payload.customerName,
                amount = payload.amount
            )
            acknowledge()
        } catch (permanentEx: NonRetryableConsumerException) {
            log.error(
                "Non-retryable SQS review event failure (fast-tracking redrive to DLQ): queueUrl={}, attempt={}, error={}",
                queueUrl, approximateReceiveCount, permanentEx.message
            )
            changeVisibilityNonBlocking(queueUrl, receiptHandle, visibilityTimeoutSeconds = 0)
            throw permanentEx
        } catch (transientEx: Exception) {
            val backoffSeconds = backoffStrategy.computeDelaySeconds(approximateReceiveCount)
            log.warn(
                "Transient SQS review consumer failure: queueUrl={}, attempt={}, nextVisibilityTimeoutSeconds={}, error={}",
                queueUrl, approximateReceiveCount, backoffSeconds, transientEx.message
            )
            changeVisibilityNonBlocking(queueUrl, receiptHandle, visibilityTimeoutSeconds = backoffSeconds)
            throw transientEx
        }
    }

    private fun parseAndUnwrapEnvelope(rawBody: String): JsonNode {
        val root = try {
            objectMapper.readTree(rawBody)
        } catch (ex: JsonProcessingException) {
            throw NonRetryableConsumerException("JSON malformado na mensagem SQS: ${ex.message}", ex)
        }
        if (!root.isObject) {
            throw NonRetryableConsumerException("Mensagem SQS deve ser um objeto JSON válido.")
        }
        return if (root.path("Type").asText() == "Notification" && root.hasNonNull("Message")) {
            try {
                objectMapper.readTree(root.get("Message").asText())
            } catch (ex: JsonProcessingException) {
                throw NonRetryableConsumerException("Conteúdo interno da notificação SNS inválido: ${ex.message}", ex)
            }
        } else {
            root
        }
    }

    private fun parseUuidField(node: JsonNode, fieldName: String): UUID {
        val raw = node.path(fieldName).asText("")
        if (raw.isBlank()) throw NonRetryableConsumerException("Campo obrigatório '$fieldName' ausente.")
        return try {
            UUID.fromString(raw)
        } catch (ex: IllegalArgumentException) {
            throw NonRetryableConsumerException("Campo '$fieldName' não é um UUID válido: '$raw'.", ex)
        }
    }

    private fun changeVisibilityNonBlocking(queueUrl: String, receiptHandle: String, visibilityTimeoutSeconds: Int) {
        try {
            sqsAsyncClient.changeMessageVisibility(
                ChangeMessageVisibilityRequest.builder()
                    .queueUrl(queueUrl)
                    .receiptHandle(receiptHandle)
                    .visibilityTimeout(visibilityTimeoutSeconds)
                    .build()
            ).join()
        } catch (visibilityEx: Exception) {
            log.error(
                "Failed to update SQS message visibility (queueUrl={}, timeout={}s): {}",
                queueUrl, visibilityTimeoutSeconds, visibilityEx.message
            )
        }
    }
}
