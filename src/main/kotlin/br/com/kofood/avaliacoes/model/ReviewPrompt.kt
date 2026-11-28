package br.com.kofood.avaliacoes.model

import jakarta.persistence.*
import java.math.BigDecimal
import java.time.LocalDateTime

enum class ReviewPromptStatus {
    PENDING_REVIEW,
    SUBMITTED
}

@Entity
@Table(name = "avaliacoes_pendentes")
class ReviewPrompt(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "pedido_id", nullable = false, unique = true)
    val orderId: Long,

    @Column(name = "pagamento_id", nullable = false)
    val paymentId: Long,

    @Column(name = "nome_cliente", nullable = false, length = 169)
    val customerName: String,

    @Column(name = "valor_pagamento", nullable = false, precision = 19, scale = 2)
    val paymentAmount: BigDecimal,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    var status: ReviewPromptStatus = ReviewPromptStatus.PENDING_REVIEW,

    @Column(name = "criado_em", nullable = false)
    val createdAt: LocalDateTime = LocalDateTime.now()
)
