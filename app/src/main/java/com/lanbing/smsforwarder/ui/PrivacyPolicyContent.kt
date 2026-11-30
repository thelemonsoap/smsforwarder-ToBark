/*
 * 短信转发助手
 *
 * 著作权人：华昊科技有限公司
 * 开发者：王士辉
 *
 * Copyright (c) 2026 华昊科技有限公司. All rights reserved.
 * 联系邮箱：huahao@email.cn
 */

package com.lanbing.smsforwarder.ui

/**
 * 隐私政策内容集中管理
 *
 * 将隐私政策的所有文案从 MainActivity 中抽离，集中在此处管理，
 * 避免硬编码在 UI 代码中，便于后续更新和维护。
 */
object PrivacyPolicyContent {

    const val LAST_UPDATED = "2026年11月30日"
    const val APP_NAME = "iForwarder"
    const val DEVELOPER = "华昊科技有限公司"
    const val CONTACT_EMAIL = "support@smsforwarder.cn"
    const val OFFICIAL_WEBSITE = "https://smsforwarder.cn/"
    const val ICP_NUMBER = "鲁ICP备2026018166号-2A"

    // 概述
    const val SUMMARY_INTRO =
        "iForwarder（以下简称\"我们\"）非常重视用户的隐私保护。本隐私政策说明了我们如何收集、使用、存储和保护您的个人信息。使用我们的应用即表示您同意本政策中描述的做法。"

    val SUMMARY_ITEMS = listOf(
        "应用名称：$APP_NAME",
        "开发者：$DEVELOPER",
        "联系邮箱：$CONTACT_EMAIL",
        "官方网站：$OFFICIAL_WEBSITE",
        "备案号：$ICP_NUMBER"
    )

    // 核心原则
    val CORE_PRINCIPLES = listOf(
        "本地处理：规则匹配在手机完成；Bark 推送的密文经指定服务器及苹果 APNs 中转",
        "不收集：不会收集您的个人信息、短信内容等敏感数据",
        "不追踪：不集成任何统计、分析或广告 SDK",
        "完全可控：所有权限和数据都由您自己掌控"
    )

    // 短信内容说明
    const val SMS_CONTENT_TITLE = "短信内容（敏感信息）"
    const val SMS_CONTENT_PURPOSE = "用途：仅在您的手机本地用于匹配关键词规则和执行转发"
    const val SMS_CONTENT_STORAGE = "存储：失败短信保存在本机私有目录用于重试；中转服务器的数据保留由服务提供方决定"
    const val SMS_CONTENT_WARNING =
        "配置转发后，Bark 通道会加密消息正文再发送到指定服务器，其他机器人通道会发送可读内容。加密不隐藏 IP、设备 Key、消息时间与长度。"

    // 配置信息
    const val CONFIG_TITLE = "配置信息"
    const val CONFIG_DESC = "通道和规则保存在本机；Bark 加密密钥由 Android 系统密钥库保护且不导出。配置导出仍含推送地址与设备 Key，请妥善保管。应用禁用系统云备份并排除设备迁移数据。"

    // 转发日志
    const val LOG_TITLE = "转发日志"
    const val LOG_DESC = "应用会在本地记录转发历史（最多200条），方便您查看和调试，这些日志仅存储在您的手机上。"

    // 权限说明
    val PERMISSION_ITEMS = listOf(
        "接收短信权限：监听设备收到的短信，用于执行转发功能",
        "通知权限：显示前台服务通知，让您知道服务正在运行",
        "读取手机状态权限：识别 SIM 卡信息；开启电话提醒后监听系统来电；开启信号提醒后读取移动网络标识，并在通话静默选项开启时监听电话状态（可选）",
        "通话记录权限：仅用于获取当前来电号码，不读取历史通话记录；未授权时提醒显示未知号码（可选）",
        "通知访问权限：主动开启应用通知转发后，仅转发您选择的应用在系统通知栏提供的标题、正文和时间（可选）",
        "通讯录权限：主动开启通讯录姓名后，仅按当前短信或来电号码查询联系人姓名，匹配姓名发送到您配置的通道；不扫描或上传整本通讯录、不缓存联系人姓名（可选）",
        "网络权限：用于转发到您配置的 Webhook，以及您主动开启的 LocalSend 局域网分享",
        "相机权限：仅在点击扫码连接时申请，用于本机识别设备二维码，不保存或上传画面（可选）",
        "前台服务权限：保持应用在后台稳定运行",
        "开机自启权限：让应用在开机后自动启动转发服务（可选）",
        "忽略电池优化权限：防止系统杀死后台服务（可选）",
        "访问网络状态权限：检测网络连接状态"
    )
    const val PERMISSION_FOOTER = "所有权限都需要您主动授权，您可以随时在系统设置中撤销。"

    // 数据存储
    const val STORAGE_LOCAL_TITLE = "本地存储"
    const val STORAGE_LOCAL_INTRO = "所有数据都存储在您手机的私有目录中，包括："
    val STORAGE_LOCAL_ITEMS = listOf(
        "转发通道和关键词配置",
        "转发历史日志",
        "应用设置",
        "应用通知来源名称及去重哈希；小组件可在本机加密保存最近推送正文，关闭正文显示会清除缓存，仅保留类型和发送时间",
        "信号提醒的最近稳定网络标识、数据 SIM 标识和时间，用于避免重复提醒",
        "信号静默的通话进行标志及结束后30秒截止时间，仅存本机，不含号码且不导出",
        "Wi-Fi连接后需要静默重建信号基准的运行标记，不含SSID或网络地址、不导出",
        "连续电量提醒的最近电量读数、档位和方向，用于避免重复提醒"
    )

    const val STORAGE_SERVER_TITLE = "服务器存储"
    const val STORAGE_SERVER_DESC =
        "应用未设置开发者数据收集接口。Bark 通道将密文发送到指定服务器，再经苹果 APNs 投递；服务器仍可看到设备 Key、IP、时间和消息长度。其他第三方机器人通道不支持此加密。"

    // 用户权利
    val USER_RIGHTS = listOf(
        "查看数据：可以在应用内查看所有转发日志",
        "删除数据：可以在应用内清空日志，或卸载应用删除所有数据",
        "控制权限：可以在系统设置中随时授予或撤销权限",
        "撤回同意：可以在应用设置中撤回隐私政策同意"
    )

    // 第三方服务
    const val THIRD_PARTY_WARNING =
        "关于转发目标：如果您配置了 Webhook 或其他第三方服务作为转发目标，短信内容会发送到该第三方。主动开启电话提醒后，当前来电号码（如已授权，通讯录匹配成功则仅显示姓名）、来电时间、SIM 卡标识和设备型号也会发送到您选择的通道。主动开启应用通知转发并授予通知访问权限后，您选择的应用通知名称、标题、正文、时间和设备型号也会发送到指定通道。主动开启信号提醒后，移动网络标识（LTE／5G）与数据 SIM 标识会发送到指定通道。主动开启通讯录姓名并授权后，匹配到的联系人姓名会替代通知中的对方号码发送；不会上传整本通讯录或保存姓名，原短信号码仍用于本机规则、去重、日志和失败重试。请您谨慎选择转发目标，并确保了解其隐私政策。我们不对第三方的数据处理负责。"
    const val THIRD_PARTY_SDK_TITLE = "第三方 SDK"
    const val THIRD_PARTY_SDK_DESC = "当前版本未集成统计、广告或崩溃上报 SDK。使用开源网络、界面和 ZXing 二维码组件；扫码在本机完成。"

    // 政策更新
    const val POLICY_UPDATE = "我们可能会不时更新本隐私政策。重大变更时，我们会通过应用内通知或其他方式告知您。建议您定期查看本政策以了解最新信息。"

    // 联系我们
    const val CONTACT_US = "如果您对本隐私政策有任何疑问或建议，请通过以下方式联系我们："
}
