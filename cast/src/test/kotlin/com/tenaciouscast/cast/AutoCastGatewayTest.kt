package com.tenaciouscast.cast

import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.ConnectMode
import com.tenaciouscast.core.FakeCastGateway
import com.tenaciouscast.core.ListLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoCastGatewayTest {
    private val sdk = FakeCastGateway()
    private val direct = FakeCastGateway()
    private val searches = mutableListOf<Boolean>()
    private val tv = CastTarget("a", "TV A")

    private fun TestScope.gateway() = AutoCastGateway(
        backgroundScope, sdk, direct, MutableStateFlow(mapOf("a" to 1)), { 0 }, { true }, ListLog(), { searches += it },
    )

    @Test
    fun `a failure selects the other gateway`() = runTest {
        val auto = gateway()
        auto.connect(1, tv)
        runCurrent()
        sdk.lost()
        runCurrent()
        auto.connect(2, tv)
        runCurrent()
        direct.lost()
        runCurrent()
        auto.connect(3, tv)
        runCurrent()
        assertEquals(listOf("connect a", "disconnect false", "connect a"), sdk.calls)
        assertEquals(listOf("connect a", "disconnect false"), direct.calls)
    }

    @Test
    fun `only the direct gateway joins a player, and failures search for a new address`() = runTest {
        val auto = gateway()
        repeat(5) {
            auto.connect(it, tv, ConnectMode.JOIN)
            runCurrent()
            direct.lost()
            runCurrent()
        }
        assertEquals(emptyList<String>(), sdk.calls)
        assertEquals(listOf(false, false, false, true), searches)
    }
}
