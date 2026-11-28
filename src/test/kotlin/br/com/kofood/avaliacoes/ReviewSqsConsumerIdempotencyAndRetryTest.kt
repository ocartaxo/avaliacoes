package br.com.kofood.avaliacoes

import br.com.kofood.avaliacoes.inbox.ProcessedEventRepository
import br.com.kofood.avaliacoes.messaging.ExponentialBackoffVisibilityStrategy
import br.com.kofood.avaliacoes.messaging.KofoodReviewsProperties
import br.com.kofood.avaliacoes.messaging.NonRetryableConsumerException
import br.com.kofood.avaliacoes.messaging.ReviewPaymentEventsSqsConsumer
import br.com.kofood.avaliacoes.repository.ReviewPromptRepository
import br.com.kofood.avaliacoes.service.ReviewPromptService
import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsAsyncClient
import java.net.InetSocketAddress
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest
@ActiveProfiles("test")
class ReviewSqsConsumerIdempotencyAndRetryTest {

    @Autowired
    lateinit var reviewPromptService: ReviewPromptService

    @Autowired
    lateinit var reviewPromptRepository: ReviewPromptRepository

    @Autowired
    lateinit var processedEventRepository: ProcessedEventRepository

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var properties: KofoodReviewsProperties

    @Autowired
    lateinit var backoffStrategy: ExponentialBackoffVisibilityStrategy

    private lateinit var mockSqsServer: HttpServer
    private lateinit var localSqsAsyncClient: SqsAsyncClient
    private val recordedVisibilityTimeouts = CopyOnWriteArrayList<Int>()

    @BeforeEach
    fun setUp() {
        processedEventRepository.deleteAll()
        reviewPromptRepository.deleteAll()
        recordedVisibilityTimeouts.clear()

        mockSqsServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mockSqsServer.createContext("/") { exchange ->
            val rawReq = String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8)
            val target = exchange.requestHeaders.getFirst("X-Amz-Target") ?: ""
            if (target.contains("ChangeMessageVisibility") || rawReq.contains("VisibilityTimeout")) {
                val timeout = if (rawReq.trim().startsWith("{")) {
                    objectMapper.readTree(rawReq).path("VisibilityTimeout").asInt(-1)
                } else {
                    Regex("VisibilityTimeout=(\\d+)").find(rawReq)?.groupValues?.get(1)?.toInt() ?: -1
                }
                if (timeout >= 0) recordedVisibilityTimeouts.add(timeout)
            }
            val respBytes = if (target.isNotEmpty()) {
                "{}".toByteArray(StandardCharsets.UTF_8)
            } else {
                "<ChangeMessageVisibilityResponse xmlns=\"http://queue.amazonaws.com/doc/2012-11-05/\"/>"
                    .toByteArray(StandardCharsets.UTF_8)
            }
            exchange.responseHeaders.add(
                "Content-Type",
                if (target.isNotEmpty()) "application/x-amz-json-1.0" else "text/xml"
            )
            exchange.sendResponseHeaders(200, respBytes.size.toLong())
            exchange.responseBody.use { it.write(respBytes) }
        }
        mockSqsServer.start()

        localSqsAsyncClient = SqsAsyncClient.builder()
            .region(Region.US_EAST_1)
            .endpointOverride(URI.create("http://127.0.0.1:${mockSqsServer.address.port}"))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .build()
    }

    @AfterEach
    fun tearDown() {
        localSqsAsyncClient.close()
        mockSqsServer.stop(0)
    }

    @Test
    fun `should persist review prompt exactly once across duplicate PAYMENT_CONFIRMED deliveries`() {
        val consumer = ReviewPaymentEventsSqsConsumer(
            reviewPromptService = reviewPromptService,
            objectMapper = objectMapper,
            sqsAsyncClient = localSqsAsyncClient,
            backoffStrategy = backoffStrategy,
            properties = properties
        )

        val eventId = UUID.randomUUID()
        val rawJson = """
            {
              "eventId": "$eventId",
              "eventType": "PAYMENT_CONFIRMED",
              "aggregateType": "PAYMENT",
              "aggregateId": "55",
              "occurredAt": "${Instant.now()}",
              "traceId": "${UUID.randomUUID()}",
              "payload": {
                "paymentId": 55,
                "orderId": 777,
                "customerName": "Ana Paula",
                "amount": 64.90,
                "status": "CONFIRMED"
              }
            }
        """.trimIndent()

        val acks = AtomicInteger(0)
        repeat(3) { attempt ->
            consumer.processMessage(
                rawBody = rawJson,
                receiptHandle = "rh-$attempt",
                queueUrl = "http://127.0.0.1:${mockSqsServer.address.port}/000000000000/kofood-reviews-payment-events-queue",
                approximateReceiveCount = attempt + 1,
                acknowledge = { acks.incrementAndGet() }
            )
        }

        assertThat(acks.get()).isEqualTo(3)
        assertThat(reviewPromptRepository.count()).isEqualTo(1L)
        assertThat(processedEventRepository.count()).isEqualTo(1L)
        assertThat(recordedVisibilityTimeouts).isEmpty()
    }

    @Test
    fun `should fast-track poison pill messages with visibilityTimeout 0`() {
        val consumer = ReviewPaymentEventsSqsConsumer(
            reviewPromptService = reviewPromptService,
            objectMapper = objectMapper,
            sqsAsyncClient = localSqsAsyncClient,
            backoffStrategy = backoffStrategy,
            properties = properties
        )

        assertThatThrownBy {
            consumer.processMessage(
                rawBody = "not-json",
                receiptHandle = "rh-bad",
                queueUrl = "http://127.0.0.1:${mockSqsServer.address.port}/000000000000/kofood-reviews-payment-events-queue",
                approximateReceiveCount = 1,
                acknowledge = {}
            )
        }.isInstanceOf(NonRetryableConsumerException::class.java)

        assertThat(recordedVisibilityTimeouts).containsExactly(0)
    }
}
