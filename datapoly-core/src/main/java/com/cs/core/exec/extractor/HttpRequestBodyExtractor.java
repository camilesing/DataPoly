// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.extractor;

import org.springframework.http.MediaType;

import jakarta.servlet.ServletInputStream;
import java.nio.charset.Charset;
import java.util.Map;

public interface HttpRequestBodyExtractor {

    boolean support(MediaType mediaType);

    Map<String, Object> read(Charset charset, ServletInputStream inputStream);
}
