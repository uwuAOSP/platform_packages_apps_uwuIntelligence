/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

// Standalone JVM checks have no Android Application. Use the same resource IDs
// and format strings as the APK, with the module directory as the working path.
final class TestStrings {
    static void use(Locale locale) {
        Path values = Path.of("res", locale.getLanguage().equals("zh") ? "values-zh" : "values");
        var strings = new HashMap<Integer, String>();
        try (var files = Files.newDirectoryStream(values, "*_strings.xml")) {
            var xml = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            for (Path file : files) {
                var nodes = xml.parse(file.toFile()).getElementsByTagName("string");
                for (int i = 0; i < nodes.getLength(); i++) {
                    Element element = (Element) nodes.item(i);
                    int id = R.string.class.getField(element.getAttribute("name")).getInt(null);
                    strings.put(id, element.getTextContent().replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\""));
                }
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        AssistantApplicationKt.setLookupString((id, args) -> {
            String format = strings.get(id);
            if (format == null) throw new AssertionError("Missing string " + id);
            return args.length == 0 ? format : String.format(locale, format, args);
        });
    }
}
