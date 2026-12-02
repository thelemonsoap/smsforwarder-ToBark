# Wi-Fi 热点提醒

在“设置 → Wi-Fi 热点提醒”开启“热点开启时推送”，并保持首页转发服务运行。系统确认手机的 Wi-Fi 热点成功开启后，发送一次提醒；关闭后再次开启会再提醒。USB、蓝牙网络共享、本地应用热点和启动失败不发送开启提醒。

首次启用会提供可跳过的资料填写。选择“跳过，仅提醒开启”，不填写任何名称或密码，也能正常提醒“Wi-Fi 热点已开启”。设置页保留补充提示和“填写或修改热点资料”入口，不会每次开启热点强制填写。

普通 Android 应用通常无法读取系统热点名称及密码。本版手动填写并记住资料，不使用所连接 Wi-Fi 的名称冒充手机热点名称。资料只影响提醒，不会改变系统热点。系统热点改名或改密码后，请同步更新此处；名称可留空。

“附带热点密码”默认关闭。主动开启并填写密码后，密码才会加入推送；密码不填也能保存和使用提醒，此时不附带密码。密码输入留空会保留已有密码。关闭此开关后，即使自定义模板保留密码变量，也不会填入已存密码。

可选择提醒通道，默认全部已配置通道。关闭端到端加密的 Bark 通道和其他机器人通道可以接触推送正文；附带密码前请核对所选通道。Bark 加密配置见 [加密与 LocalSend 密钥传输步骤](BARK_ENCRYPTION_GUIDE.md)。

点击“编辑提醒内容”，或进入“设置 → 推送模板 → 热点 → Wi-Fi 热点开启”，可自定义完整正文。支持：

| 变量 | 内容 |
| --- | --- |
| `{{HotspotName}}` | 手动保存的热点名称，未填时为空 |
| `{{HotspotNameLine}}` | 换行及完整的热点名称一行，未填时整行为空 |
| `{{HotspotPassword}}` | 主动开启附带且已保存的密码，否则为空 |
| `{{PasswordLine}}` | 换行及完整的密码一行，不附带时整行为空 |
| `{{Time}}` / `{{Device}}` / `{{Channel}}` | 开启事件时间、手机型号及推送通道名称 |
| `{{Content}}` / `{{DefaultMessage}}` | 根据当前附带密码选择生成的默认正文 |

模板预览只用虚构的示例密码。建议通过密码变量插入，不要把真实密码手工写死在模板中；普通模板会随业务配置导出。

手动保存的热点资料属于本机设置，不随业务配置导出。已存密码通过 AndroidKeyStore 保护的 AES-GCM 加密保存，不写入日志、小组件或发送队列文件；小组件只显示热点开启摘要。导入业务配置后，“附带热点密码”会关闭，需主动重新开启，避免将本机密码发送到新导入的目标。

监听使用系统热点状态事件，无周期扫描、定位权限或热点控制操作。Android 12L 以后该事件不是粘性广播：请先运行首页服务，再开启热点；应用未运行时的事件不会补发。不同手机系统可能限制热点事件，监听状态可在此设置页查看，不要求关闭应用重试。

实现依据：[Android 热点配置权限](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android16-release/framework/java/android/net/wifi/WifiManager.java#6359)、[AOSP 热点事件](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/main/service/java/com/android/server/wifi/SoftApManager.java#785)、[系统保护广播](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/res/AndroidManifest.xml#425)。
