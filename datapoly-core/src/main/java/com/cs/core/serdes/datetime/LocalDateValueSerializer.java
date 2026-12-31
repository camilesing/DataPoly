// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.serdes.datetime;

import cn.hutool.core.date.DatePattern;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

public class LocalDateValueSerializer extends StdSerializer<LocalDate> {

    private static final String DEFAULT_PATTERN = DatePattern.NORM_DATE_PATTERN;

    private String pattern;

    public LocalDateValueSerializer(String pattern) {
        super(LocalDate.class);
        this.pattern = StringUtils.defaultIfBlank(pattern, DEFAULT_PATTERN);
    }

    @Override
    public void serialize(LocalDate value, JsonGenerator jsonGenerator, SerializerProvider serializerProvider)
            throws IOException {
        if (value != null) {
            // Use DateTimeFormatter instead of SimpleDateFormat for LocalDate
            // Read timezone from config; fall back to Asia/Shanghai if not configured
            jsonGenerator.writeString(value.format(DateTimeFormatter.ofPattern(pattern)));
        }
    }
}
