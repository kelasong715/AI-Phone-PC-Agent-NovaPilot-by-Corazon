package com.novapilot.agent

import com.novapilot.agent.core.UrlNetworkPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.URI

class UrlNetworkPolicyTest {

    @Test
    fun privateAndLocalAddressClassification_coversIpv4AndIpv6() {
        val blocked = listOf(
            "127.0.0.1", "10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "0.0.0.0", "198.18.0.1", "224.0.0.1", "255.255.255.255",
            "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1"
        )
        for (text in blocked) {
            val addr = InetAddress.getByName(text)
            assertTrue("应判定为私有/本地：$text", UrlNetworkPolicy.isPrivateOrLocalAddress(addr))
        }
        val allowed = listOf("8.8.8.8", "1.1.1.1", "93.184.216.34", "2606:4700:4700::1111")
        for (text in allowed) {
            val addr = InetAddress.getByName(text)
            assertFalse("应允许公网地址：$text", UrlNetworkPolicy.isPrivateOrLocalAddress(addr))
        }
    }

    @Test
    fun rejectReason_handlesLiteralsLocalhostAndResolverResults() {
        assertNull(
            UrlNetworkPolicy.rejectReason(URI("https://example.com/a")) {
                arrayOf(InetAddress.getByName("93.184.216.34"))
            }
        )
        val loopbackUri = URI("http://127.0.0.1:8080/x")
        assertNotNull(UrlNetworkPolicy.rejectReason(loopbackUri) { arrayOf(InetAddress.getByName("127.0.0.1")) })
        assertNotNull(UrlNetworkPolicy.rejectReason(URI("http://localhost/")) { arrayOf(InetAddress.getByName("127.0.0.1")) })
        assertNotNull(UrlNetworkPolicy.rejectReason(URI("http://app.localhost/")) { error("不应解析 .localhost 域名") })
        assertNotNull(UrlNetworkPolicy.rejectReason(URI("http://[::1]/")) { arrayOf(InetAddress.getByName("::1")) })
        assertNotNull(UrlNetworkPolicy.rejectReason(URI("http://192.168.0.2/")) { arrayOf(InetAddress.getByName("192.168.0.2")) })
        // 域名解析结果中只要有一个私网地址就拒绝，防止多 A 记录绕过
        val mixed = UrlNetworkPolicy.rejectReason(URI("https://mixed.example/")) {
            arrayOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.1.2.3"))
        }
        assertNotNull(mixed)
        val dnsFail = UrlNetworkPolicy.rejectReason(URI("https://missing.invalid/")) {
            throw java.net.UnknownHostException("missing.invalid")
        }
        assertTrue(dnsFail!!.contains("无法解析域名"))
        assertNotNull(UrlNetworkPolicy.rejectReason(URI("ftp://example.com/")) { arrayOf(InetAddress.getByName("93.184.216.34")) })
    }
}