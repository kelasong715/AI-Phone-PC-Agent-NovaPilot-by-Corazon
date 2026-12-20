package com.novapilot.agent.core

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * web_fetch / 联网工具的地址安全策略：拒绝访问本机、局域网、链路本地、组播与保留地址，
 * 防止模型被提示词诱导探测设备或内网服务。解析域名或每次重定向后都要重新校验。
 */
object UrlNetworkPolicy {
    fun isPrivateOrLocalAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return true
        }
        val raw = address.address
        if (address is Inet4Address && raw.size == 4) return isPrivateIpv4(raw)
        if (address is Inet6Address && raw.size == 16) {
            // fc00::/7 唯一本地地址（ULA）
            if ((raw[0].toInt() and 0xFE) == 0xFC) return true
            // IPv4-mapped（::ffff:a.b.c.d）与 IPv4-compatible（::a.b.c.d）地址按内嵌 IPv4 判断
            val prefixZero = (0 until 10).all { raw[it].toInt() == 0 }
            val b10 = raw[10].toInt() and 0xFF
            val b11 = raw[11].toInt() and 0xFF
            val mapped = prefixZero && ((b10 == 0xFF && b11 == 0xFF) || (b10 == 0 && b11 == 0))
            if (mapped) {
                val v4 = byteArrayOf(raw[12], raw[13], raw[14], raw[15])
                if (isPrivateIpv4(v4)) return true
            }
        }
        return false
    }

    private fun isPrivateIpv4(raw: ByteArray): Boolean {
        val a = raw[0].toInt() and 0xFF
        val b = raw[1].toInt() and 0xFF
        val c = raw[2].toInt() and 0xFF
        return a == 0 ||                                   // 0.0.0.0/8
            a == 10 ||                                     // 10.0.0.0/8
            a == 127 ||                                    // 127.0.0.0/8 回环
            (a == 100 && b in 64..127) ||                  // 100.64.0.0/10 运营商 NAT
            (a == 169 && b == 254) ||                      // 169.254.0.0/16 链路本地
            (a == 172 && b in 16..31) ||                   // 172.16.0.0/12
            (a == 192 && b == 168) ||                      // 192.168.0.0/16
            (a == 192 && b == 0 && c == 0) ||              // 192.0.0.0/24 IETF 保留
            (a == 198 && (b == 18 || b == 19)) ||          // 198.18.0.0/15 基准测试
            a >= 224                                       // 组播与保留（224.0.0.0/4、240.0.0.0/4）
    }

    /** 返回 null 表示允许抓取；否则返回面向用户的中文拒绝/失败原因。 */
    fun rejectReason(
        uri: URI,
        resolve: (String) -> Array<InetAddress>
    ): String? {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "只支持 http/https 网址"
        val host = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]")
        if (host.isNullOrBlank()) return "网址格式不正确"
        val normalized = host.lowercase().trimEnd('.')
        if (normalized == "localhost" || normalized.endsWith(".localhost")) {
            return "出于安全考虑，已拦截本机/局域网地址（$host）"
        }
        val addresses = try {
            resolve(host)
        } catch (e: Exception) {
            return "无法解析域名「$host」：${e.message ?: e.javaClass.simpleName}"
        }
        if (addresses.isEmpty()) return "无法解析域名「$host」"
        if (addresses.any { isPrivateOrLocalAddress(it) }) {
            return "出于安全考虑，已拦截本机/局域网地址（$host）"
        }
        return null
    }
}