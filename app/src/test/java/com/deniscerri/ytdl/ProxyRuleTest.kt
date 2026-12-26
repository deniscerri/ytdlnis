package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.ProxyRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProxyRuleTest {
    @Test fun blankIsNull() { assertNull(ProxyRule.normalize("")); assertNull(ProxyRule.normalize("  ")); assertNull(ProxyRule.normalize(null)) }
    @Test fun hostPortGetsSocks5() { assertEquals("socks5://127.0.0.1:1080", ProxyRule.normalize("127.0.0.1:1080")) }
    @Test fun schemeKept() { assertEquals("http://127.0.0.1:8080", ProxyRule.normalize(" http://127.0.0.1:8080 ")) }
}
