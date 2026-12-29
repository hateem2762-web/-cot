package dev.icode.mobile.domain.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneShowTest {
    @Test fun `circles and arrows are read from their lines`() {
        val marks = PhoneShow.parse("circle 5 | Buna bas\narrow 3 up | Kaydır; arrow 10,20 7")!!
        assertEquals(PhoneShow.Wanted(false, PhoneShow.Target.Element(5), null, null, "Buna bas"), marks[0])
        assertEquals(PhoneDirection.Up, marks[1].direction)
        assertEquals(PhoneShow.Target.Point(10, 20), marks[2].from)
        assertEquals(PhoneShow.Target.Element(7), marks[2].to)
    }

    @Test fun `only a stop word on its own stops the drawing`() {
        assertEquals(true, PhoneShow.isStop(" Dur. "))
        assertEquals(false, PhoneShow.isStop("tamam buna bas"))
    }

    @Test fun `anything else, and more than four marks, is refused`() {
        assertNull(PhoneShow.parse("square 5"))
        assertNull(PhoneShow.parse("arrow 5"))
        assertNull(PhoneShow.parse(List(5) { "circle 1" }.joinToString("\n")))
    }
}
