package br.com.kofood.avaliacoes.repository

import br.com.kofood.avaliacoes.model.ReviewPrompt
import org.springframework.data.jpa.repository.JpaRepository
import java.util.Optional

interface ReviewPromptRepository : JpaRepository<ReviewPrompt, Long> {
    fun findByOrderId(orderId: Long): Optional<ReviewPrompt>
}
