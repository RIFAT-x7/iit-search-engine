import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import javax.xml.namespace.QName;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlObject;

/** Resolves the Western font slots used by legacy text in a limited Word style profile. */
final class DocxRunFont {
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private final Map<String, XmlObject> styles = new HashMap<>();
    private final XmlObject defaults;
    private String defaultParagraph;
    private String defaultCharacter;
    private boolean tableDefault;
    private boolean ambiguous;

    DocxRunFont(XWPFStyles source) {
        XmlObject root = source == null ? null : source.getCtStyles();
        var cascade = new Cascade();
        defaults = cascade.single(cascade.single(cascade.single(root, "docDefaults"), "rPrDefault"), "rPr");
        ambiguous = cascade.uncertain;
        if (source == null) { return; }
        for (var style : source.getStyles()) {
            XmlObject xml = style.getCTStyle();
            String id = style.getStyleId();
            if (id == null || styles.putIfAbsent(id, xml) != null) { ambiguous = true; }
            if (!enabled(attribute(xml, "default"), false)) { continue; }
            switch (String.valueOf(attribute(xml, "type"))) {
                case "paragraph" -> {
                    if (defaultParagraph != null || id == null) { ambiguous = true; }
                    defaultParagraph = id;
                }
                case "character" -> {
                    if (defaultCharacter != null || id == null) { ambiguous = true; }
                    defaultCharacter = id;
                }
                case "table" -> tableDefault = true;
                default -> { }
            }
        }
    }

    record Font(String ascii, String highAnsi) {
        boolean legacyCandidate(String text) {
            return text.codePoints().allMatch(cp -> (cp < 0x0980 || cp > 0x09ff)
                    && "sutonnymj".equals(cp < 128 ? ascii : highAnsi));
        }
    }

    Font resolve(XmlObject paragraph, XmlCursor run, boolean tableStyleUncertain) {
        if (ambiguous || tableStyleUncertain) { return null; }
        var font = new Cascade();
        XmlObject properties = font.single(run.getObject(), "rPr");
        font.apply(defaults);
        font.style(font.styleId(font.single(paragraph, "pPr"), "pStyle", defaultParagraph), "paragraph");
        font.style(font.styleId(properties, "rStyle", defaultCharacter), "character");
        font.apply(properties);
        return font.uncertain ? null : new Font(font.ascii, font.highAnsi);
    }

    boolean tableStyleUncertain(XmlObject table) {
        return tableDefault || child(child(table, "tblPr"), "tblStyle") != null;
    }

    private final class Cascade {
        String ascii;
        String highAnsi;
        boolean uncertain;

        void style(String id, String type) {
            var chain = new ArrayList<XmlObject>();
            var seen = new HashSet<String>();
            while (id != null) {
                XmlObject style = styles.get(id);
                if (style == null || !type.equals(attribute(style, "type")) || !seen.add(id) || chain.size() == 64) {
                    uncertain = true;
                    return;
                }
                chain.add(style);
                id = styleId(style, "basedOn", null);
            }
            for (var style : chain.reversed()) { apply(single(style, "rPr")); }
        }

        void apply(XmlObject properties) {
            if (properties == null) { return; }
            for (String name : new String[]{"vanish", "webHidden", "specVanish", "rtl", "cs"}) {
                XmlObject flag = single(properties, name);
                if (flag != null && enabled(attribute(flag, "val"), true)) { uncertain = true; }
            }
            XmlObject fonts = single(properties, "rFonts");
            if (fonts == null) { return; }
            ascii = slot(fonts, "ascii", "asciiTheme", ascii);
            highAnsi = slot(fonts, "hAnsi", "hAnsiTheme", highAnsi);
            String hint = attribute(fonts, "hint");
            if (hint != null && !"default".equals(hint)) { uncertain = true; }
        }

        private String styleId(XmlObject parent, String element, String fallback) {
            XmlObject reference = single(parent, element);
            if (reference == null) { return fallback; }
            String value = attribute(reference, "val");
            return value == null ? "" : value;
        }

        private XmlObject single(XmlObject parent, String local) {
            XmlObject result = child(parent, local);
            if (result != null) {
                try (var cursor = result.newCursor()) {
                    if (cursor.toNextSibling(name(local))) { uncertain = true; }
                }
            }
            return result;
        }
    }

    private static String slot(XmlObject fonts, String slot, String theme, String inherited) {
        if (attribute(fonts, theme) != null) { return null; }
        String value = attribute(fonts, slot);
        return value == null ? inherited : value.strip().toLowerCase(Locale.ROOT);
    }

    private static boolean enabled(String value, boolean absent) {
        return value == null ? absent : !("false".equals(value) || "0".equals(value) || "off".equals(value));
    }

    private static XmlObject child(XmlObject parent, String local) {
        if (parent == null) { return null; }
        try (var cursor = parent.newCursor()) {
            return cursor.toChild(name(local)) ? cursor.getObject() : null;
        }
    }

    private static String attribute(XmlObject node, String local) {
        if (node == null) { return null; }
        try (var cursor = node.newCursor()) { return cursor.getAttributeText(name(local)); }
    }

    private static QName name(String local) { return new QName(WORD, local); }
}
