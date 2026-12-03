package com.example.carwithin

/** 仪表二维码里的连接参数。 */
data class InstrumentQr(
    val ssid: String,
    val password: String,
    val ip: String,
    val port1: Int,
    val port2: Int,
    val key: String,
    val mac: String,
)

/**
 * 解析仪表/车辆二维码。兼容 URL 查询串与 `k=v&k=v` 两种形式，
 * key 大小写不敏感（ssid/pwd/ip/port1/port2/key/mac）。
 */
fun parseInstrumentQr(text: String): InstrumentQr? {
    val query = text.substringAfter('?', text).substringBefore('#')
    val map = LinkedHashMap<String, String>()
    for (part in query.split('&')) {
        val index = part.indexOf('=')
        if (index <= 0) continue
        val name = part.substring(0, index).trim().lowercase()
        val value = runCatching {
            java.net.URLDecoder.decode(part.substring(index + 1), "UTF-8")
        }.getOrDefault(part.substring(index + 1))
        map[name] = value
    }
    val ssid = map["ssid"] ?: return null
    return InstrumentQr(
        ssid = ssid,
        password = map["pwd"] ?: map["password"] ?: "",
        ip = map["ip"] ?: map["host"] ?: "192.168.4.1",
        port1 = map["port1"]?.toIntOrNull() ?: 8200,
        port2 = map["port2"]?.toIntOrNull() ?: 11113,
        key = map["key"] ?: "",
        mac = map["mac"] ?: "",
    )
}
