package io.kest.graphql

import graphql.language.BooleanValue
import graphql.language.IntValue
import graphql.language.StringValue
import java.math.BigInteger
import kotlin.test.*

class ScalarsTest {
    @Test fun `literals in a query become plain values`() {
        assertEquals("text", Scalars.literal(StringValue.newStringValue("text").build()))
        assertEquals(5L, Scalars.literal(IntValue.newIntValue().value(BigInteger.valueOf(5)).build()))
        assertEquals(true, Scalars.literal(BooleanValue.newBooleanValue(true).build()))
    }
}
