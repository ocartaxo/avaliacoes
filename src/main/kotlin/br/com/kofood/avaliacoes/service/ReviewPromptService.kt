package br.com.kofood.avaliacoes.service

import br.com.kofood.avaliacoes.inbox.ProcessedEventRepository
import br.com.kofood.avaliacoes.model.ReviewPrompt
import br.com.kofood.avaliacoes.repository.ReviewPromptRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.UUID

@Service
class ReviewPromptService(
    private val reviewPromptRepository: ReviewPromptRepository,
    private val processedEventRepository: ProcessedEventRepository
) {
    private val log = LoggerFactory.getLogger(ReviewPromptService::class.java)

    @Transactional(readOnly = true)
    fun listAll(pageable: Pageable): Page<ReviewPrompt> = reviewPromptRepository.findAll(pageable)

    @Transactional
    fun registerReviewPromptIdempotently(
        eventId: UUID,
        eventType: String,
        orderId: Long,
        paymentId: Long,
        customerName: String,
        amount: BigDecimal
    ): Boolean {
        val newlyRecorded = processedEventRepository.tryMarkProcessed(
            eventId = eventId,
            eventType = eventType,
            consumerName = CONSUMER_NAME
        )
        if (!newlyRecorded) {
            log.info("Duplicate payment event ignored by avaliacoes Inbox: eventId={}, orderId={}", eventId, orderId)
            return false
        }

        val existingForOrder = reviewPromptRepository.findByOrderId(orderId)
        if (existingForOrder.isEmpty) {
            reviewPromptRepository.save(
                ReviewPrompt(
                    orderId = orderId,
                    paymentId = paymentId,
                    customerName = customerName,
                    paymentAmount = amount
                )
            )
            log.info(
                "Solicitação de avaliação registrada com sucesso: orderId={}, paymentId={}, customer={}",
                orderId, paymentId, customerName
            )
        }
        return true
    }

    @Transactional
    fun recordIgnoredEventIdempotently(eventId: UUID, eventType: String) {
        processedEventRepository.tryMarkProcessed(
            eventId = eventId,
            eventType = eventType,
            consumerName = CONSUMER_NAME
        )
    }

    companion object {
        const val CONSUMER_NAME = "avaliacoes-ms"
    }
}
