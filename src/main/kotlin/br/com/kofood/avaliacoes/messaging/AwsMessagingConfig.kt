package br.com.kofood.avaliacoes.messaging

import io.awspring.cloud.sqs.config.SqsMessageListenerContainerFactory
import io.awspring.cloud.sqs.listener.acknowledgement.handler.AcknowledgementMode
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsAsyncClient
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName
import java.net.URI
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.min

@ConfigurationProperties(prefix = "kofood")
data class KofoodReviewsProperties(
    val messaging: ReviewsMessagingProperties = ReviewsMessagingProperties()
)

data class ReviewsMessagingProperties(
    val reviewsPaymentEventsQueue: String = "kofood-reviews-payment-events-queue",
    val reviewsPaymentEventsQueueUrl: String = "http://localhost:4566/000000000000/kofood-reviews-payment-events-queue",
    val retryBaseDelaySeconds: Int = 2,
    val retryMaxDelaySeconds: Int = 60,
    val retryMaxJitterSeconds: Int = 2
)

class NonRetryableConsumerException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

@Component
class ExponentialBackoffVisibilityStrategy(
    private val properties: KofoodReviewsProperties
) {
    fun computeDelaySeconds(approximateReceiveCount: Int): Int {
        val msgProps = properties.messaging
        val safeAttempt = approximateReceiveCount.coerceAtLeast(1)
        val shift = (safeAttempt - 1).coerceIn(0, 16)
        val exponential = msgProps.retryBaseDelaySeconds.toLong() * (1L shl shift)
        val capped = min(msgProps.retryMaxDelaySeconds.toLong(), exponential).toInt()
        val jitter = if (msgProps.retryMaxJitterSeconds > 0) {
            ThreadLocalRandom.current().nextInt(0, msgProps.retryMaxJitterSeconds + 1)
        } else {
            0
        }
        return (capped + jitter).coerceIn(1, 43_200)
    }
}

@Configuration
class AwsMessagingConfig(
    @Value("\${spring.cloud.aws.region.static:us-east-1}") private val region: String,
    @Value("\${spring.cloud.aws.endpoint:}") private val endpoint: String,
    @Value("\${spring.cloud.aws.credentials.access-key:}") private val accessKey: String,
    @Value("\${spring.cloud.aws.credentials.secret-key:}") private val secretKey: String
) {

    @Bean
    @ConditionalOnMissingBean(SqsAsyncClient::class)
    fun sqsAsyncClient(): SqsAsyncClient {
        val builder = SqsAsyncClient.builder().region(Region.of(region))
        if (endpoint.isNotBlank()) builder.endpointOverride(URI.create(endpoint))
        if (accessKey.isNotBlank() && secretKey.isNotBlank()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create())
        }
        return builder.build()
    }

    @Bean
    fun manualAckSqsListenerContainerFactory(sqsAsyncClient: SqsAsyncClient): SqsMessageListenerContainerFactory<Any> {
        return SqsMessageListenerContainerFactory.builder<Any>()
            .sqsAsyncClient(sqsAsyncClient)
            .configure { options ->
                options.acknowledgementMode(AcknowledgementMode.MANUAL)
                options.messageSystemAttributeNames(listOf(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT))
            }
            .build()
    }
}
