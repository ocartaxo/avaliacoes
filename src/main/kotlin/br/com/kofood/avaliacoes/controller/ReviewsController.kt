package br.com.kofood.avaliacoes.controller

import br.com.kofood.avaliacoes.model.ReviewPrompt
import br.com.kofood.avaliacoes.service.ReviewPromptService
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.web.PageableDefault
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/avaliacoes")
class ReviewsController(
    private val service: ReviewPromptService
) {
    @GetMapping
    fun list(@PageableDefault(size = 10) pageable: Pageable): ResponseEntity<Page<ReviewPrompt>> =
        ResponseEntity.ok(service.listAll(pageable))
}
