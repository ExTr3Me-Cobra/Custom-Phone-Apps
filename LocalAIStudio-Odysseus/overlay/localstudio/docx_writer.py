"""Markdown to Word (.docx) using only the standard library (from the earlier Local AI Studio v2)."""
import html as html_lib
import io
import re
import zipfile


def _docx_runs(text: str) -> str:
    out = []
    for part in re.split(r"(\*\*[^*]+\*\*|`[^`]+`|\*[^*\s][^*]*\*)", text):
        if not part:
            continue
        props = ""
        if part.startswith("**") and part.endswith("**") and len(part) > 4:
            part, props = part[2:-2], "<w:b/>"
        elif part.startswith("`") and part.endswith("`") and len(part) > 2:
            part, props = part[1:-1], '<w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>'
        elif part.startswith("*") and part.endswith("*") and len(part) > 2:
            part, props = part[1:-1], "<w:i/>"
        part = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r"\1 (\2)", part)
        out.append(f'<w:r>{"<w:rPr>" + props + "</w:rPr>" if props else ""}<w:t xml:space="preserve">'
                   f'{html_lib.escape(part, quote=False)}</w:t></w:r>')
    return "".join(out)


def _docx_p(text: str, style: str = "", extra: str = "") -> str:
    sty = '<w:pStyle w:val="%s"/>' % style if style else ""
    ppr = "<w:pPr>" + sty + extra + "</w:pPr>" if (style or extra) else ""
    return f"<w:p>{ppr}{_docx_runs(text)}</w:p>"


def markdown_to_docx(md: str, title: str = "") -> bytes:
    """Turn a Markdown answer into a simple Word document (headings, lists, bold/italic, code, tables)."""
    md = re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f]", "", str(md or ""))      # characters Word calls a corrupt file
    body, lines, i = [], md.replace("\r\n", "\n").split("\n"), 0
    first = next((ln.strip() for ln in lines if ln.strip()), "")
    if title and re.sub(r"^#+\s*", "", first).strip().lower() == str(title).strip().lower():
        title = ""                                        # the text already opens with that heading
    code_props = '<w:shd w:val="clear" w:color="auto" w:fill="F2F2F2"/><w:spacing w:after="0"/>'
    while i < len(lines):
        line = lines[i]
        fence = re.match(r"^\s*(```+|~~~+)", line)
        if fence:
            i += 1
            while i < len(lines) and not lines[i].strip().startswith(fence.group(1)):
                t = html_lib.escape(lines[i], quote=False)
                body.append(f'<w:p><w:pPr>{code_props}</w:pPr><w:r><w:rPr><w:rFonts w:ascii="Consolas" '
                            f'w:hAnsi="Consolas"/><w:sz w:val="19"/></w:rPr><w:t xml:space="preserve">{t}</w:t></w:r></w:p>')
                i += 1
            i += 1
            continue
        if line.strip().startswith("|") and i + 1 < len(lines) and re.match(r"^\s*\|?[\s:|-]+\|?\s*$", lines[i + 1]) \
                and "-" in lines[i + 1]:
            rows = []
            while i < len(lines) and lines[i].strip().startswith("|"):
                if not re.match(r"^\s*\|?[\s:|-]+\|?\s*$", lines[i]):
                    rows.append([c.strip() for c in lines[i].strip().strip("|").split("|")])
                i += 1
            if not rows:
                continue
            cols = max(len(r) for r in rows)
            border = "".join(f'<w:{b} w:val="single" w:sz="4" w:color="999999"/>'
                             for b in ("top", "left", "bottom", "right", "insideH", "insideV"))
            xml = f'<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblBorders>{border}</w:tblBorders></w:tblPr>'
            for ri, r in enumerate(rows):
                xml += "<w:tr>" + "".join(
                    "<w:tc><w:tcPr><w:tcW w:w=\"0\" w:type=\"auto\"/></w:tcPr>"
                    + _docx_p(("**" + c + "**") if ri == 0 and c else c) + "</w:tc>"
                    for c in r + [""] * (cols - len(r))) + "</w:tr>"
            body.append(xml + "</w:tbl>" + "<w:p/>")
            continue
        h = re.match(r"^(#{1,6})\s+(.*)$", line)
        b = re.match(r"^(\s*)[-*+]\s+(.*)$", line)
        n = re.match(r"^(\s*)(\d+)[.)]\s+(.*)$", line)
        if h:
            body.append(_docx_p(h.group(2).strip("# "), f"Heading{min(len(h.group(1)), 3)}"))
        elif b:
            body.append(_docx_p("\u2022 " + b.group(2), "", f'<w:ind w:left="{360 + 360 * (len(b.group(1)) // 2)}" w:hanging="240"/>'))
        elif n:
            body.append(_docx_p(f"{n.group(2)}. " + n.group(3), "", f'<w:ind w:left="{360 + 360 * (len(n.group(1)) // 2)}" w:hanging="300"/>'))
        elif re.match(r"^\s*(---+|\*\*\*+)\s*$", line):
            body.append('<w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="6" w:color="999999"/></w:pBdr></w:pPr></w:p>')
        elif line.startswith(">"):
            body.append(_docx_p(line.lstrip("> "), "", '<w:ind w:left="480"/>'))
        elif line.strip():
            body.append(_docx_p(line))
        i += 1
    if title.strip():
        body.insert(0, _docx_p(title.strip(), "Title"))
    ns = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"'
    document = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document {ns}><w:body>{"".join(body)}'
                '<w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" '
                'w:left="1440" w:header="720" w:footer="720" w:gutter="0"/></w:sectPr></w:body></w:document>')
    def style(sid, name, size, extra=""):
        return (f'<w:style w:type="paragraph" w:styleId="{sid}"><w:name w:val="{name}"/><w:basedOn w:val="Normal"/>'
                f'<w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="80"/></w:pPr>'
                f'<w:rPr><w:b/>{extra}<w:sz w:val="{size}"/></w:rPr></w:style>')
    styles = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:styles {ns}>'
              '<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/>'
              '<w:sz w:val="22"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" '
              'w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>'
              '<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>'
              + style("Title", "Title", 40) + style("Heading1", "heading 1", 32) + style("Heading2", "heading 2", 28)
              + style("Heading3", "heading 3", 24) + "</w:styles>")
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml",
                   '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                   '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                   '<Default Extension="xml" ContentType="application/xml"/>'
                   '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
                   '<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>')
        z.writestr("_rels/.rels",
                   '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                   '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>')
        z.writestr("word/_rels/document.xml.rels",
                   '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                   '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>')
        z.writestr("word/document.xml", document)
        z.writestr("word/styles.xml", styles)
    return buf.getvalue()

