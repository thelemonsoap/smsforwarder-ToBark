/*
 * 短信转发助手
 *
 * 著作权人：华昊科技有限公司
 * 开发者：王士辉
 *
 * Copyright (c) 2026 华昊科技有限公司. All rights reserved.
 * 联系邮箱：huahao@email.cn
 */

package com.lanbing.smsforwarder.utils

import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.ForwardResult
import com.lanbing.smsforwarder.ForwardErrorType
import com.lanbing.smsforwarder.ForwardedMessageKind
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Webhook 发送工具类
 *
 * 封装所有 Webhook 消息构建和发送逻辑，供 SmsReceiver 和 SmsForegroundService 共享使用，
 * 消除重复代码，统一错误处理和消息格式。
 */
object WebhookSender {
    /** Optional success observer. Widget/storage failures cannot change the forwarding result. */
    @Volatile internal var onMessageSent: ((String, ForwardedMessageKind) -> Unit)? = null

    internal fun visibleMessage(json: JSONObject): String = when {
        json.opt("body") is String -> json.optString("body")
        json.optJSONObject("text") != null -> json.optJSONObject("text")!!.optString("content")
        json.optJSONObject("content") != null -> json.optJSONObject("content")!!.optString("text")
        json.opt("message") is String -> json.optString("message")
        else -> json.optString("content", "")
    }


    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val urlRegex = Regex("""^https?://[^\s/$.?#].[^\s]*$""", RegexOption.IGNORE_CASE)

    /**
     * 验证 Webhook URL 格式是否有效
     */
    fun isValidUrl(url: String): Boolean {
        return urlRegex.matches(url)
    }

    /**
     * 发送短信转发消息到指定 Webhook
     *
     * @param webhookUrl Webhook 地址
     * @param sender 发送方号码
     * @param content 短信内容
     * @param receiverPhoneNumber 接收方本机号码（可选）
     * @param type 通道类型
     * @param showSenderPhone 是否显示发送方号码
     * @param highlightVerificationCode 是否突出显示验证码
     * @param messageTemplate 自定义消息模板（null 则使用默认模板）
     * @param matchedKeyword 命中的关键词（用于模板占位符）
     * @param channelName 通道名称（用于模板占位符）
     * @return 转发结果
     */
    fun sendSmsForward(
        webhookUrl: String,
        sender: String,
        content: String,
        receiverPhoneNumber: String?,
        type: ChannelType,
        showSenderPhone: Boolean,
        highlightVerificationCode: Boolean,
        messageTemplate: String? = null,
        matchedKeyword: String? = null,
        channelName: String? = null,
        senderContactName: String? = null,
        encryptionKey: String? = null,
        encryptBark: Boolean = true,
        deviceName: String = ""
    ): ForwardResult {
        val params = MessageTemplateRenderer.TemplateParams(
            sender = sender,
            content = content,
            receiverPhone = receiverPhoneNumber,
            verificationCode = if (highlightVerificationCode) VerificationCodeExtractor.extract(content) else null,
            matchedKeyword = matchedKeyword,
            channelName = channelName,
            contactName = senderContactName,
            deviceName = deviceName
        )

        val json = when (type) {
            ChannelType.FEISHU -> buildFeishuSmsMessage(params, showSenderPhone, highlightVerificationCode, messageTemplate)
            ChannelType.WECHAT -> buildWechatSmsMessage(params, showSenderPhone, highlightVerificationCode, messageTemplate)
            ChannelType.DINGTALK -> buildDingtalkSmsMessage(params, showSenderPhone, highlightVerificationCode, messageTemplate)
            ChannelType.GENERIC_WEBHOOK -> buildGenericSmsMessage(params, showSenderPhone, highlightVerificationCode, messageTemplate)
        }

        return sendJsonRequest(webhookUrl, json, type, encryptionKey, ForwardedMessageKind.SMS, encryptBark = encryptBark)
    }

    /**
     * 发送测试消息到指定 Webhook（用于验证通道配置是否正确）
     */
    fun sendTestMessage(webhookUrl: String, type: ChannelType, channelName: String? = null, encryptionKey: String? = null, encryptBark: Boolean = true, deviceName: String = ""): ForwardResult {
        val params = MessageTemplateRenderer.TemplateParams(
            sender = "10086",
            content = "【iForwarder】这是一条测试消息，用于验证通道配置是否正常。\n如果您收到此消息，说明配置成功！",
            receiverPhone = null,
            verificationCode = "123456",
            matchedKeyword = "测试",
            channelName = channelName,
            deviceName = deviceName
        )

        val json = when (type) {
            ChannelType.WECHAT -> buildWechatSmsMessage(params, showSenderPhone = true, highlightVerificationCode = true, template = null)
            ChannelType.DINGTALK -> buildDingtalkSmsMessage(params, showSenderPhone = true, highlightVerificationCode = true, template = null)
            ChannelType.FEISHU -> buildFeishuSmsMessage(params, showSenderPhone = true, highlightVerificationCode = true, template = null)
            ChannelType.GENERIC_WEBHOOK -> buildGenericSmsMessage(params, showSenderPhone = true, highlightVerificationCode = true, template = null)
        }

        return sendJsonRequest(webhookUrl, json, type, encryptionKey, ForwardedMessageKind.TEST, encryptBark = encryptBark)
    }

    /**
     * 发送简单文本消息到指定 Webhook（用于电量提醒、充电提醒等）
     */
    fun sendTextMessage(webhookUrl: String, message: String, type: ChannelType, encryptionKey: String? = null,
                        messageKind: ForwardedMessageKind = ForwardedMessageKind.OTHER,
                        localDisplayMessage: String? = null, encryptBark: Boolean = true): ForwardResult {
        val json = when (type) {
            ChannelType.WECHAT -> buildWechatTextMessage(message)
            ChannelType.DINGTALK -> buildDingtalkTextMessage(message)
            ChannelType.FEISHU -> buildFeishuTextMessage(message)
            ChannelType.GENERIC_WEBHOOK -> buildGenericTextMessage(message)
        }

        return sendJsonRequest(webhookUrl, json, type, encryptionKey, messageKind, localDisplayMessage, encryptBark)
    }

    /**
     * 发送 JSON 请求并返回结果
     */
    internal fun isSecureBarkUrl(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        return url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
            url.query == null && url.fragment == null && url.pathSegments.filter { it.isNotEmpty() }.size == 1
    }

    private fun sendJsonRequest(webhookUrl: String, json: JSONObject, type: ChannelType, encryptionKey: String?, messageKind: ForwardedMessageKind, localDisplayMessage: String? = null, encryptBark: Boolean = true): ForwardResult {
        if (type != ChannelType.GENERIC_WEBHOOK && webhookUrl.toHttpUrlOrNull()?.host == "api.day.app") {
            return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE, "Bark 地址必须选择 Bark 通道")
        }
        val visible = visibleMessage(json)
        if (visible.isBlank()) return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE, "模板结果为空，已停止发送；不会回退到短信全文")
        val payload = if (type == ChannelType.GENERIC_WEBHOOK) {
            if (!isSecureBarkUrl(webhookUrl)) return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE,
                "Bark 通道需要 https://服务器/设备Key/，不能包含额外路径或查询参数")
            if (!encryptBark) JSONObject().put("body", visible) else {
            if (!BarkEncryption.isValidKey(encryptionKey)) return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE,
                "请编辑通道，配置与 iPhone Bark 一致的 32 位加密密钥；已阻止明文发送")
            try {
                // Only ciphertext and IV leave this device. No redundant plaintext metadata.
                BarkEncryption.encrypt(JSONObject().put("body", visible), encryptionKey!!)
            } catch (_: Exception) {
                return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE, "消息加密失败，已停止发送")
            }
            }
        } else json
        // APNs has a 4 KB payload limit; leave space for the server's APS envelope.
        if (type == ChannelType.GENERIC_WEBHOOK && payload.toString().toByteArray(Charsets.UTF_8).size > 3000) {
            return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE, "推送消息过长，请缩短模板或正文后重试")
        }
        val req = try {
            Request.Builder().url(webhookUrl).post(payload.toString().toRequestBody(JSON)).build()
        } catch (_: Exception) {
            return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE, "推送地址无效")
        }

        return try {
            HttpClient.instance.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    if (type == ChannelType.GENERIC_WEBHOOK) {
                        val accepted = try { JSONObject(resp.body?.string().orEmpty()).optInt("code", -1) == 200 }
                            catch (_: Exception) { false }
                        if (!accepted) return ForwardResult.failure(ForwardErrorType.NON_RETRYABLE, "Bark 未确认接收，请检查设备 Key 和服务器")
                    }
                    try { onMessageSent?.invoke(localDisplayMessage ?: visible, messageKind) } catch (_: Exception) { /* Keep delivery successful. */ }
                    ForwardResult.success()
                } else {
                    // Do not log a server response that could echo content, URL, or keys.
                    val errorMsg = "推送服务器返回 HTTP ${resp.code}"

                    // 4xx 客户端错误不可重试，其他可重试
                    val errorType = if (resp.code in 400..499) ForwardErrorType.NON_RETRYABLE else ForwardErrorType.RETRYABLE

                    ForwardResult.failure(errorType, errorMsg)
                }
            }
        } catch (e: java.net.SocketTimeoutException) {
            ForwardResult.failure(ForwardErrorType.RETRYABLE, "连接超时")
        } catch (e: java.net.UnknownHostException) {
            ForwardResult.failure(ForwardErrorType.RETRYABLE, "域名解析失败")
        } catch (e: java.net.ConnectException) {
            ForwardResult.failure(ForwardErrorType.RETRYABLE, "连接被拒绝")
        } catch (e: java.io.IOException) {
            ForwardResult.failure(ForwardErrorType.RETRYABLE, "网络请求失败")
        } catch (e: Exception) {
            ForwardResult.failure(ForwardErrorType.RETRYABLE, "发送失败")
        }
    }

    // ==================== 短信转发消息构建 ====================

    /**
     * 构建消息正文文本：优先使用自定义模板，否则使用默认格式
     */
    private fun buildMessageText(
        params: MessageTemplateRenderer.TemplateParams,
        showSenderPhone: Boolean,
        highlightVerificationCode: Boolean,
        template: String?
    ): String {
        return if (!template.isNullOrBlank()) {
            MessageTemplateRenderer.render(template, params)
        } else {
            MessageTemplateRenderer.buildDefaultMessage(params, showSenderPhone, highlightVerificationCode)
        }
    }

    private fun buildWechatSmsMessage(
        params: MessageTemplateRenderer.TemplateParams,
        showSenderPhone: Boolean,
        highlightVerificationCode: Boolean,
        template: String?
    ): JSONObject {
        val json = JSONObject()
        json.put("msgtype", "text")
        val text = JSONObject()
        text.put("content", buildMessageText(params, showSenderPhone, highlightVerificationCode, template))
        json.put("text", text)
        return json
    }

    private fun buildDingtalkSmsMessage(
        params: MessageTemplateRenderer.TemplateParams,
        showSenderPhone: Boolean,
        highlightVerificationCode: Boolean,
        template: String?
    ): JSONObject {
        val json = JSONObject()
        json.put("msgtype", "text")
        val text = JSONObject()
        text.put("content", buildMessageText(params, showSenderPhone, highlightVerificationCode, template))
        json.put("text", text)
        return json
    }

    private fun buildFeishuSmsMessage(
        params: MessageTemplateRenderer.TemplateParams,
        showSenderPhone: Boolean,
        highlightVerificationCode: Boolean,
        template: String?
    ): JSONObject {
        val json = JSONObject()
        json.put("msg_type", "text")
        val text = JSONObject()
        text.put("text", buildMessageText(params, showSenderPhone, highlightVerificationCode, template))
        json.put("content", text)
        return json
    }

    private fun buildGenericSmsMessage(
        params: MessageTemplateRenderer.TemplateParams,
        showSenderPhone: Boolean,
        highlightVerificationCode: Boolean,
        template: String?
    ): JSONObject {
        val body = if (!template.isNullOrBlank()) MessageTemplateRenderer.render(template, params)
            else MessageTemplateRenderer.buildDefaultMessage(params, showSenderPhone, highlightVerificationCode)
        return JSONObject().put("body", body)
    }

    // ==================== 纯文本消息构建（电量/充电提醒等） ====================

    private fun buildWechatTextMessage(message: String): JSONObject {
        val json = JSONObject()
        val text = JSONObject()
        text.put("content", message)
        json.put("msgtype", "text")
        json.put("text", text)
        return json
    }

    private fun buildDingtalkTextMessage(message: String): JSONObject {
        val json = JSONObject()
        val text = JSONObject()
        text.put("content", message)
        json.put("msgtype", "text")
        json.put("text", text)
        return json
    }

    private fun buildFeishuTextMessage(message: String): JSONObject {
        val json = JSONObject()
        val text = JSONObject()
        text.put("text", message)
        json.put("msg_type", "text")
        json.put("content", text)
        return json
    }

    private fun buildGenericTextMessage(message: String): JSONObject {
        val json = JSONObject()
        json.put("message", message)
        json.put("body", message)
        return json
    }
}
