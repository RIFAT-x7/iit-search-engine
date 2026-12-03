package edu.du.iit.spl1.docworker;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.model.PAPX;
import org.apache.poi.hwpf.sprm.TableSprmUncompressor;
import org.apache.poi.hwpf.usermodel.CharacterRun;
import org.apache.poi.hwpf.usermodel.Paragraph;
import org.apache.poi.hwpf.usermodel.Range;

final class DocText {
    record Para(Paragraph model, PAPX properties) {
        int start() { return model.getStartOffset(); }
        int end() { return model.getEndOffset(); }
    }

    static String extract(HWPFDocument doc, DocAdmission.Fib fib) throws IOException, DocAdmission.Rejected {
        WordProfile.checkStoriesAndPieces(doc, fib.mainUnits());
        Range main = doc.getRange();
        String raw = main.text();
        DocAdmission.require(main.getStartOffset() == 0 && main.getEndOffset() == fib.mainUnits()
                && raw.length() == fib.mainUnits() && raw.endsWith("\r"), "main-story-coverage");
        var paragraphs = paragraphs(doc, main);
        var footnotes = WordProfile.footnotes(doc, raw.length());
        var runs = runs(doc, main, footnotes);
        var fields = WordProfile.fields(doc);
        var logical = new LogicalDoc(raw, runs, WordProfile.fieldMarkers(doc, raw.length()), fields, footnotes);
        var renderer = logical.renderer();
        int tables = 0;
        for (int i = 0; i < paragraphs.size();) {
            var p = paragraphs.get(i);
            if (p.model().isInTable()) {
                i = table(main, paragraphs, i, renderer);
                tables++;
            } else {
                renderer.body(p.end());
                i++;
            }
        }
        String canonical = renderer.finish();
        DocAdmission.log("accepted-model mainUnits=" + raw.length() + " paragraphs=" + paragraphs.size()
                + " runs=" + runs.size() + " tables=" + tables + " fields=" + fields.size()
                + " footnoteAnchors=" + footnotes.size());
        return canonical;
    }

    private static List<Para> paragraphs(HWPFDocument doc, Range main) throws DocAdmission.Rejected {
        List<Para> result = new ArrayList<>();
        int cursor = 0;
        for (PAPX pap : doc.getParagraphTable().getParagraphs()) {
            if (pap.getStart() >= main.getEndOffset()) { break; }
            int i = result.size();
            DocAdmission.require(i < main.numParagraphs(), "unexposed-paragraph");
            var p = main.getParagraph(i);
            DocAdmission.require(pap.getStart() == cursor && cursor == p.getStartOffset()
                    && pap.getEnd() == p.getEndOffset() && pap.getEnd() > cursor
                    && pap.getEnd() <= main.getEndOffset(), "paragraph-coverage");
            DocAdmission.require(p.getIlfo() == 0 && p.getStyleIndex() == 0 && !p.isEmbeddedCellMark()
                    && (p.isInTable() ? p.getTableLevel() == 1 : p.getTableLevel() == 0 && !p.isTableRowEnd())
                    && pap.getSprmBuf().findSprm(Paragraph.SPRM_PROPRMARK) == null,
                    "unsupported-paragraph-structure-style-or-revision");
            result.add(new Para(p, pap));
            cursor = pap.getEnd();
        }
        DocAdmission.require(cursor == main.getEndOffset() && result.size() == main.numParagraphs(),
                "incomplete-paragraph-coverage");
        return result;
    }

    private static List<LogicalDoc.Run> runs(HWPFDocument doc, Range main, Set<Integer> notes)
            throws DocAdmission.Rejected {
        var style = doc.getStyleSheet().getCharacterStyle(0);
        DocAdmission.require(style != null && !style.isFVanish() && !style.isFFldVanish()
                && !style.isFRMarkDel() && !style.isFRMark() && !style.isFSpec(), "unsupported-base-character-style");
        List<LogicalDoc.Run> result = new ArrayList<>();
        for (var chp : doc.getCharacterTable().getTextRuns()) {
            if (chp.getStart() >= main.getEndOffset()) { break; }
            int i = result.size();
            DocAdmission.require(i < main.numCharacterRuns(), "unexposed-character-run");
            CharacterRun r = main.getCharacterRun(i);
            DocAdmission.require(r != null && r.getStartOffset() == chp.getStart() && r.getEndOffset() == chp.getEnd(),
                    "clipped-or-unmatched-run");
            var grp = chp.getSprmBuf();
            var characterStyle = grp.findSprm(CharacterRun.SPRM_ISTD);
            boolean noteStyle = r.isSpecialCharacter() && r.getEndOffset() == r.getStartOffset() + 1
                    && notes.contains(r.getStartOffset());
            DocAdmission.require((characterStyle == null || noteStyle)
                    && grp.findSprm(CharacterRun.SPRM_PROPRMARK) == null
                    && !r.isObj() && !r.isData() && !r.isOle2(), "unsupported-character-style-revision-or-object");
            int flags = (r.isVanished() || r.isFldVanished() ? LogicalDoc.HIDDEN : 0)
                    | (r.isMarkedInserted() ? LogicalDoc.INSERTED : 0)
                    | (r.isMarkedDeleted() ? LogicalDoc.DELETED : 0)
                    | (r.isSpecialCharacter() ? LogicalDoc.SPECIAL : 0);
            result.add(new LogicalDoc.Run(r.getStartOffset(), r.getEndOffset(), flags));
        }
        DocAdmission.require(result.size() == main.numCharacterRuns(), "incomplete-character-run-list");
        return result;
    }

    private static int table(Range main, List<Para> paragraphs, int index, LogicalDoc.Renderer renderer)
            throws DocAdmission.Rejected {
        int start = index;
        while (index < paragraphs.size() && paragraphs.get(index).model().isInTable()) { index++; }
        int expectedEnd = paragraphs.get(index - 1).end();
        var table = main.getTable(paragraphs.get(start).model());
        DocAdmission.require(table.getStartOffset() == paragraphs.get(start).start()
                && table.getEndOffset() == expectedEnd && table.getTableLevel() == 1 && table.numRows() > 0,
                "table-coverage");
        int p = start;
        for (int r = 0; r < table.numRows(); r++) {
            var row = table.getRow(r);
            DocAdmission.require(p < index && row.getStartOffset() == paragraphs.get(p).start()
                    && row.getEndOffset() <= expectedEnd && row.numCells() > 0, "row-coverage");
            renderer.startRow();
            for (int c = 0; c < row.numCells(); c++) {
                var cell = row.getCell(c);
                DocAdmission.require(p < index && cell.getStartOffset() == paragraphs.get(p).start()
                        && cell.getEndOffset() < row.getEndOffset() && !cell.isMerged() && !cell.isFirstMerged()
                        && !cell.isVerticallyMerged() && !cell.isFirstVerticallyMerged(), "cell-coverage-or-merge");
                renderer.startCell(c == 0);
                boolean complete = false;
                while (p < index && paragraphs.get(p).end() <= cell.getEndOffset()) {
                    Para para = paragraphs.get(p++);
                    DocAdmission.require(!para.model().isTableRowEnd(), "row-marker-in-cell");
                    complete = para.end() == cell.getEndOffset();
                    renderer.cell(para.end(), complete);
                    if (complete) { break; }
                }
                DocAdmission.require(complete, "incomplete-cell");
            }
            DocAdmission.require(p < index, "missing-row-terminator");
            Para marker = paragraphs.get(p++);
            var stored = TableSprmUncompressor.uncompressTAP(marker.properties().getSprmBuf());
            DocAdmission.require(marker.model().isTableRowEnd() && marker.end() == row.getEndOffset()
                    && stored.getItcMac() == row.numCells(), "row-terminator-or-cell-count-disagreement");
            renderer.rowEnd(marker.end());
        }
        DocAdmission.require(p == index, "unowned-table-paragraph");
        return index;
    }
}