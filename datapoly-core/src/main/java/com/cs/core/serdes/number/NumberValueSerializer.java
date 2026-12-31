// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.serdes.number;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import org.apache.commons.lang3.math.NumberUtils;

import java.io.IOException;
import java.math.*;

public class NumberValueSerializer extends StdSerializer<Number> {

    /** Sentinel of "no scale configured": the BigDecimal is written exactly as the database returned it. */
    static final int NO_SCALE = Integer.MIN_VALUE;

    private final int decimalScale;

    public NumberValueSerializer(String numberScaleStr) {
        super(Number.class);
        this.decimalScale = parseScale(numberScaleStr);
    }

    /**
     * Only an explicit integer configures a scale. Absent, blank or unparsable text used to mean the
     * built-in scale of 6, which silently truncated (floored) every high-precision amount; it now keeps
     * the database precision — the number of decimals in a response may therefore vary with the data
     * until the API configures a scale. A negative scale is legal and rounds away digits.
     */
    static int parseScale(String numberScaleStr) {
        if (null == numberScaleStr) {
            return NO_SCALE;
        }
        try {
            return Integer.parseInt(numberScaleStr);
        } catch (NumberFormatException e) {
            return NO_SCALE;
        }
    }

    @Override
    public void serialize(Number value, JsonGenerator jsonGenerator, SerializerProvider serializerProvider)
            throws IOException {
        if (value != null) {
            if (value instanceof BigDecimal) {
                BigDecimal decimal = (BigDecimal) value;
                if (NO_SCALE != decimalScale) {
                    decimal = decimal.setScale(this.decimalScale, RoundingMode.FLOOR);
                }
                jsonGenerator.writeNumber(decimal);
            } else if (value instanceof BigInteger) {
                jsonGenerator.writeNumber((BigInteger) value);
            } else if (value instanceof Long) {
                jsonGenerator.writeNumber(value.longValue());
            } else if (value instanceof Double) {
                jsonGenerator.writeNumber(value.doubleValue());
            } else if (value instanceof Float) {
                jsonGenerator.writeNumber(value.floatValue());
            } else if (!(value instanceof Integer) && !(value instanceof Byte) && !(value instanceof Short)) {
                jsonGenerator.writeNumber(value.toString());
            } else {
                jsonGenerator.writeNumber(value.intValue());
            }
        }
    }

}
