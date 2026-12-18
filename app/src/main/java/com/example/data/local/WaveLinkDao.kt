package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WaveLinkDao {

    @Query("SELECT * FROM peer_profiles ORDER BY lastSeenMs DESC")
    fun observePeers(): Flow<List<PeerProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: PeerProfileEntity)

    @Query("SELECT * FROM peer_profiles WHERE peerId = :peerId LIMIT 1")
    suspend fun getPeerById(peerId: String): PeerProfileEntity?

    @Query("UPDATE peer_profiles SET unreadCount = unreadCount + 1 WHERE peerId = :peerId")
    suspend fun incrementUnread(peerId: String)

    @Query("UPDATE peer_profiles SET unreadCount = 0 WHERE peerId = :peerId")
    suspend fun clearUnread(peerId: String)

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun observeMessages(conversationId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages ORDER BY timestamp DESC")
    fun observeAllMessagesDesc(): Flow<List<ChatMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity)

    @Query("UPDATE chat_messages SET deliveryStatus = :status WHERE msgId = :msgId")
    suspend fun updateDeliveryStatus(msgId: String, status: Int)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId")
    suspend fun clearConversation(conversationId: String)
}
