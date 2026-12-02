package io.kest.firebase

import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.AndroidNotification
import com.google.firebase.messaging.ApnsConfig
import com.google.firebase.messaging.Aps
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.Notification
import io.kest.core.Provided

enum class FcmPriority { HIGH, NORMAL }

data class FcmNotification(val title: String? = null, val body: String? = null, val imageUrl: String? = null)

data class FcmAndroid(val priority: FcmPriority? = null, val channelId: String? = null, val sound: String? = null, val color: String? = null)

data class FcmApns(val sound: String? = null, val badge: Int? = null)

/**
 * One notification. Give exactly one target: [token] (a device), [topic] or [condition]. The multicast and batch calls take their tokens
 * or messages separately, so the target fields are ignored there.
 */
data class FcmMessage(
    val token: String? = null,
    val topic: String? = null,
    val condition: String? = null,
    val notification: FcmNotification? = null,
    val data: Map<String, String>? = null,
    val android: FcmAndroid? = null,
    val apns: FcmApns? = null,
)

/** The result of a send to many devices. [responses] is in the same order as the tokens or messages sent. */
data class FcmMulticastResult(val successCount: Int, val failureCount: Int, val responses: List<FcmSendResult>)

data class FcmSendResult(val success: Boolean, val messageId: String?, val error: Throwable?)

data class FcmTopicResult(val successCount: Int, val failureCount: Int)

/** NestJS `FirebaseMessagingService`: Firebase Cloud Messaging for devices, topics and conditions. */
@Provided
class FirebaseMessagingService(private val messaging: FirebaseMessaging) {
    suspend fun sendToDevice(token: String, message: FcmMessage): String = blocking { messaging.send(message.copy(token = token).toMessage()) }

    suspend fun sendToTopic(topic: String, message: FcmMessage): String = blocking { messaging.send(message.copy(topic = topic).toMessage()) }

    suspend fun sendToCondition(condition: String, message: FcmMessage): String = blocking { messaging.send(message.copy(condition = condition).toMessage()) }

    /** Sends the same message to each device in [tokens]. Each device is one message in a single batch, so up to 500 per call. */
    suspend fun sendToDevices(tokens: List<String>, message: FcmMessage): FcmMulticastResult = blocking {
        messaging.sendEach(tokens.map { message.copy(token = it).toMessage() }).toResult()
    }

    /** Sends each message on its own. Each must have a target. */
    suspend fun sendAll(messages: List<FcmMessage>): FcmMulticastResult = blocking {
        messaging.sendEach(messages.map { it.toMessage() }).toResult()
    }

    suspend fun subscribeToTopic(tokens: List<String>, topic: String): FcmTopicResult = blocking {
        messaging.subscribeToTopic(tokens, topic).let { FcmTopicResult(it.successCount, it.failureCount) }
    }

    suspend fun unsubscribeFromTopic(tokens: List<String>, topic: String): FcmTopicResult = blocking {
        messaging.unsubscribeFromTopic(tokens, topic).let { FcmTopicResult(it.successCount, it.failureCount) }
    }
}

private fun com.google.firebase.messaging.BatchResponse.toResult(): FcmMulticastResult = FcmMulticastResult(
    successCount = successCount,
    failureCount = failureCount,
    responses = responses.map { FcmSendResult(it.isSuccessful, it.messageId, it.exception) },
)

/** Builds the SDK message for one target. Exactly one of token, topic or condition must be set. */
@Suppress("DEPRECATION") // The SDK marks Message.Builder.setToken deprecated without naming a replacement; it is the only way to address a device.
internal fun FcmMessage.toMessage(): Message {
    val targets = listOfNotNull(token, topic, condition)
    require(targets.size == 1) { "A message needs exactly one of token, topic or condition; got ${targets.size}" }
    val builder = Message.builder()
    token?.let { builder.setToken(it) }
    topic?.let { builder.setTopic(it) }
    condition?.let { builder.setCondition(it) }
    applyCommon(builder)
    return builder.build()
}

/** The parts every message shares. Both message types take them with the same setters, so this is written once for each. */
internal fun FcmMessage.applyCommon(target: Message.Builder) {
    notification?.let { target.setNotification(it.toApi()) }
    android?.let { target.setAndroidConfig(it.toApi()) }
    apns?.let { target.setApnsConfig(it.toApi()) }
    data?.let { target.putAllData(it) }
}

private fun FcmNotification.toApi(): Notification {
    val b = Notification.builder()
    title?.let { b.setTitle(it) }
    body?.let { b.setBody(it) }
    imageUrl?.let { b.setImage(it) }
    return b.build()
}

private fun FcmAndroid.toApi(): AndroidConfig {
    val notification = AndroidNotification.builder()
    channelId?.let { notification.setChannelId(it) }
    sound?.let { notification.setSound(it) }
    color?.let { notification.setColor(it) }
    val b = AndroidConfig.builder().setNotification(notification.build())
    priority?.let { b.setPriority(if (it == FcmPriority.HIGH) AndroidConfig.Priority.HIGH else AndroidConfig.Priority.NORMAL) }
    return b.build()
}

private fun FcmApns.toApi(): ApnsConfig {
    val aps = Aps.builder()
    sound?.let { aps.setSound(it) }
    badge?.let { aps.setBadge(it) }
    return ApnsConfig.builder().setAps(aps.build()).build()
}
