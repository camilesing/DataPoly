// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.serdes.datetime;

import cn.hutool.core.date.DatePattern;
import com.cs.core.util.JacksonUtils;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.TimeZone;

public class TimestampValueSerializer extends StdSerializer<Timestamp> {

    private static final String DEFAULT_PATTERN = DatePattern.NORM_DATETIME_PATTERN;

    private String pattern;

    public TimestampValueSerializer(String pattern) {
        super(Timestamp.class);
        this.pattern = StringUtils.defaultIfBlank(pattern, DEFAULT_PATTERN);
    }

    @Override
    public void serialize(Timestamp value, JsonGenerator jsonGenerator, SerializerProvider serializerProvider)
            throws IOException {
        if (value != null) {
            SimpleDateFormat sdf = new SimpleDateFormat(pattern);
            // Read timezone from config; fall back to Asia/Shanghai if not configured
            sdf.setTimeZone(TimeZone.getTimeZone(JacksonUtils.getTimezone()));
            jsonGenerator.writeString(sdf.format(value));
        }
    }
}
