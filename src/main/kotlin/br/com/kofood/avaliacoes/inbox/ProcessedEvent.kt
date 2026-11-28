package br.com.kofood.avaliacoes.inbox

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.SQLException
import java.sql.Timestamp
import java.time.LocalDateTime
import java.util.UUID

@Entity
@Table(name = "processed_events")
class ProcessedEvent(
    @Id
    @Column(name = "event_id", nullable = false)
    val eventId: UUID,

    @Column(name = "event_type", nullable = false, length = 64)
    val eventType: String,

    @Column(name = "consumer_name", nullable = false, length = 64)
    val consumerName: String,

    @Column(name = "processed_at", nullable = false)
    val processedAt: LocalDateTime = LocalDateTime.now()
)

@Repository
class ProcessedEventRepository(
    private val jdbcTemplate: JdbcTemplate
) {
    fun tryMarkProcessed(eventId: UUID, eventType: String, consumerName: String): Boolean {
        return jdbcTemplate.execute(ConnectionCallback { conn ->
            val savepoint = conn.setSavepoint("inbox_dedup")
            try {
                conn.prepareStatement(
                    """
                    INSERT INTO processed_events (event_id, event_type, consumer_name, processed_at)
                    VALUES (?, ?, ?, ?)
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, eventId)
                    ps.setString(2, eventType)
                    ps.setString(3, consumerName)
                    ps.setTimestamp(4, Timestamp.valueOf(LocalDateTime.now()))
                    ps.executeUpdate()
                }
                conn.releaseSavepoint(savepoint)
                true
            } catch (ex: SQLException) {
                conn.rollback(savepoint)
                if (ex.sqlState == "23505" || ex.errorCode == 23505) {
                    false
                } else {
                    throw ex
                }
            }
        }) ?: false
    }

    fun count(): Long =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events", Long::class.java) ?: 0L

    fun deleteAll() {
        jdbcTemplate.update("DELETE FROM processed_events")
    }
}
