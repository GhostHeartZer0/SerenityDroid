package com.example.serenitydroid.model

data class ChatMessage(
    val id: Long,
    val senderType: SenderType,
    var text: String,
    val attachmentUri: String? = null,
    val attachmentType: String? = null
)

enum class SenderType {
    USER, BOT, SYSTEM
}


