package com.gabrieli2806.iphoneutilities.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoreTest {
    @Test fun keys() {
        assertEquals(listOf(0x04), Keys.of('a'))
        assertEquals(listOf(Keys.SHIFT, 0x1D), Keys.of('Z'))
        assertEquals(listOf(0x1E), Keys.of('1'))
        assertEquals(listOf(0x27), Keys.of('0'))
        assertEquals(listOf(0x2C), Keys.of(' '))
        assertEquals(listOf(0x33), Keys.of(';'))
        assertEquals(listOf(Keys.SHIFT, 0x38), Keys.of('?'))
        assertEquals(listOf(Keys.SHIFT, 0x34), Keys.of('"'))
        assertEquals(listOf(Keys.ENTER), Keys.of('\n'))
        assertNull(Keys.of('ñ'))
        assertNull(Keys.of('\u0000'))
    }

    @Test fun edges() {
        assertEquals("bottom", edgeAt(0.5f, 0.99f))
        assertEquals("top", edgeAt(0.5f, 0f))
        assertEquals("left", edgeAt(0f, 0.5f))
        assertEquals("right", edgeAt(1f, 0.5f))
        assertEquals("none", edgeAt(0.5f, 0.5f))
    }

    @Test fun typing() {
        assertEquals(Typed.Strokes(listOf(listOf(0x04), listOf(Keys.SHIFT, 0x1E))), Typed.of("a!"))
        assertEquals(Typed.Paste("año"), Typed.of("año"))
        assertEquals(Typed.Paste("a".repeat(41)), Typed.of("a".repeat(41)))
        assertNull(Typed.of(""))
    }

    @Test fun composing() {
        val c = Composer()
        assertEquals(Composer.Edit(0, "ho"), c.compose("ho"))
        assertEquals(Composer.Edit(0, "la"), c.compose("hola"))
        assertEquals(Composer.Edit(3, "ey "), c.commit("hey "))
        assertEquals(Composer.Edit(0, "x"), c.commit("x"))
    }

    @Test fun pairingFiles() {
        assertEquals("00001234-0011223344556677", udidOfPairingFile("00001234-0011223344556677.plist"))
        assertEquals("00001234-0011223344556677", udidOfPairingFile("00001234-0011223344556677 (1).plist"))
        assertNull(udidOfPairingFile("SystemConfiguration.plist"))
        assertNull(udidOfPairingFile("../00001234-0011223344556677.plist"))
    }

    @Test fun folders() {
        assertEquals("/DCIM", folderAbove("/DCIM/100APPLE", "/"))
        assertEquals("/", folderAbove("/DCIM", "/"))
        assertEquals("/", folderAbove("/", "/"))
        assertEquals("/Documents", folderAbove("/Documents", "/Documents"))
    }
}
