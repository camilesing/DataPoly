// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.serdes.number;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import org.junit.Test;

import java.io.IOException;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

/**
 * Number serialization dispatch: every Number flavor the Jackson tree can hand over must
 * reach a matching writeNumber overload, BigDecimal is floored to the configured scale,
 * and exotic Number types fall back to their string form.
 */
public class NumberValueSerializerTest {

    private String serialized(NumberValueSerializer serializer, Number value) throws IOException {
        StringWriter writer = new StringWriter();
        try (JsonGenerator generator = new JsonFactory().createGenerator(writer)) {
            generator.writeStartObject();
            generator.writeFieldName("v");
            serializer.serialize(value, generator, null);
            generator.writeEndObject();
            generator.flush();
        }
        return writer.toString();
    }

    @Test
    public void nullValueWritesNothing() throws IOException {
        // Jackson emits the field-name colon together with the value, so a skipped value
        // leaves just the bare name inside the object
        assertEquals("{\"v\"}", serialized(new NumberValueSerializer(null), null));
    }

    @Test
    public void bigDecimalIsFlooredToTheConfiguredScale() throws IOException {
        NumberValueSerializer scale2 = new NumberValueSerializer("2");
        assertEquals("{\"v\":3.14}", serialized(scale2, new BigDecimal("3.149")));
        // ROUND_FLOOR rounds towards negative infinity: negatives move away from zero
        assertEquals("{\"v\":-3.15}", serialized(scale2, new BigDecimal("-3.149")));
    }

    @Test
    public void unconfiguredScaleKeepsTheDatabasePrecision() throws IOException {
        // "abc", "", " " and null configure nothing: no scale is applied, so a high-precision amount is
        // no longer silently floored to six decimals (the number of decimals now follows the data)
        for (String unconfigured : new String[]{"abc", "", "  ", null, "6.0"}) {
            NumberValueSerializer serializer = new NumberValueSerializer(unconfigured);
            assertEquals("scale string [" + unconfigured + "]", NumberValueSerializer.NO_SCALE,
                    NumberValueSerializer.parseScale(unconfigured));
            assertEquals("{\"v\":3.141592653589}", serialized(serializer,
                    new BigDecimal("3.141592653589")));
        }
        // a trailing-zero scale is part of the value and is kept too
        assertEquals("{\"v\":1.500}", serialized(new NumberValueSerializer(null), new BigDecimal("1.500")));
    }

    @Test
    public void anExplicitScaleStillFloors() throws IOException {
        // Integer.MIN_VALUE is the sentinel and can never be a configured scale (the save-time bound is ±1000)
        assertEquals(0, NumberValueSerializer.parseScale("0"));
        assertEquals(-2, NumberValueSerializer.parseScale("-2"));
        assertEquals("{\"v\":1234}", serialized(new NumberValueSerializer("0"), new BigDecimal("1234.9")));
        assertEquals("{\"v\":-1235}", serialized(new NumberValueSerializer("0"), new BigDecimal("-1234.9")));
        // an explicit 6 is what the old default did
        assertEquals("{\"v\":3.141592}", serialized(new NumberValueSerializer("6"),
                new BigDecimal("3.141592653589")));
    }

    @Test
    public void eachNumberFlavorUsesItsOwnWriter() throws IOException {
        NumberValueSerializer serializer = new NumberValueSerializer("2");
        assertEquals("{\"v\":123}", serialized(serializer, new BigInteger("123")));
        assertEquals("{\"v\":5}", serialized(serializer, 5L));
        assertEquals("{\"v\":1.5}", serialized(serializer, 1.5D));
        assertEquals("{\"v\":2.5}", serialized(serializer, 2.5F));
        assertEquals("{\"v\":7}", serialized(serializer, 7));
        assertEquals("{\"v\":3}", serialized(serializer, (byte) 3));
        assertEquals("{\"v\":9}", serialized(serializer, (short) 9));
    }

    @Test
    public void exoticNumberTypesFallBackToStringForm() throws IOException {
        // AtomicInteger/AtomicLong are Number but none of the boxed flavors: toString path
        assertEquals("{\"v\":4}", serialized(new NumberValueSerializer(null), new AtomicInteger(4)));
        assertEquals("{\"v\":-9}", serialized(new NumberValueSerializer(null), new AtomicLong(-9L)));
    }
}
