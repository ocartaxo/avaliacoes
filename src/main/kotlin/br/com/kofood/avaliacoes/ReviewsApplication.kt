package br.com.kofood.avaliacoes

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@ConfigurationPropertiesScan
@SpringBootApplication
class ReviewsApplication

fun main(args: Array<String>) {
    runApplication<ReviewsApplication>(*args)
}
