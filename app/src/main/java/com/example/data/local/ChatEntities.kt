package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

object DeliveryStatus {
    const val SENDING = 0
    const val SENT = 1
    const val DELIVERED = 2
}

@Entity(tableName = "peer_profiles")
data class PeerProfileEntity(
    @PrimaryKey val peerId: String,
    val name: String,
    val lastIp: String,
    val avatarHue: Int = 165,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0
)

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey val msgId: String,
    val conversationId: String,
    val senderId: String,
    val senderName: String,
    val text: String,
    val timestamp: Long,
    val isFromMe: Boolean,
    val deliveryStatus: Int = DeliveryStatus.SENT
)
