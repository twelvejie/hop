/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.hop.pipeline.transforms.excelinput.staxpoi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;
import java.util.Map;
import org.apache.commons.io.IOUtils;
import org.apache.hop.core.spreadsheet.IKCell;
import org.apache.hop.core.spreadsheet.IKSheet;
import org.apache.hop.core.spreadsheet.KCellType;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStringsTable;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFRichTextString;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTXf;

class StaxPoiSheetTest {

  private static final String BP_SHEET =
      "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
          + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
          + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
          + "%s"
          + "</worksheet>";

  private static final String SHEET_DATE_NO_V =
      String.format(
          BP_SHEET,
          " <dimension ref=\"A1:A3\"/>"
              + " <sheetData>"
              + "   <row r=\"1\" spans=\"1:1\">"
              + "     <c r=\"A1\" s=\"1\" t=\"s\"><v>0</v></c>"
              + "   </row>"
              + "   <row r=\"2\" spans=\"1:1\">"
              + "     <c r=\"A2\" s=\"2\"><v>42248</v></c>"
              + "   </row>"
              + "   <row r=\"3\" spans=\"1:1\">"
              + "     <c r=\"A3\" s=\"2\"/>"
              + "   </row>"
              + " </sheetData>");

  private static final String SHEET_1 =
      String.format(
          BP_SHEET,
          " <dimension ref=\"B2:F5\"/>"
              + " <sheetData>"
              + "  <row r=\"2\" spans=\"2:6\"><c r=\"B2\" t=\"s\"><v>0</v></c><c r=\"C2\" t=\"s\"><v>1</v></c>"
              + "    <c r=\"D2\" t=\"s\"><v>2</v></c><c r=\"E2\" t=\"s\"><v>3</v></c><c r=\"F2\" t=\"s\"><v>4</v></c></row>"
              + "  <row r=\"3\" spans=\"2:6\"><c r=\"B3\" t=\"s\"><v>5</v></c><c r=\"C3\" s=\"1\"><v>40428</v></c>"
              + "    <c r=\"D3\"><v>75</v></c><c r=\"E3\" t=\"b\"><v>1</v></c><c r=\"F3\"><f>D3</f><v>75</v></c></row>"
              + "  <row r=\"4\" spans=\"2:6\"><c r=\"B4\" t=\"s\"><v>6</v></c><c r=\"C4\" s=\"1\"><v>40429</v></c>"
              + "    <c r=\"D4\"><v>42</v></c><c r=\"E4\" t=\"b\"><v>0</v></c><c r=\"F4\"><f>F3+D4</f><v>117</v></c></row>"
              + "  <row r=\"5\" spans=\"2:6\"><c r=\"B5\" t=\"s\"><v>7</v></c><c r=\"C5\" s=\"1\"><v>40430</v></c>"
              + "    <c r=\"D5\"><v>93</v></c><c r=\"E5\" t=\"b\"><v>1</v></c><c r=\"F5\"><f>F4+D5</f><v>210</v></c></row>"
              + " </sheetData>");

  private static final String SHEET_EMPTY =
      String.format(BP_SHEET, "<dimension ref=\"A1\"/><sheetData/>");

  // xlsx does not store empty rows: rows 3, 4 and 6 are missing from the sheet XML, row 7 is
  // stored but has no value. Mirrors a real report where reading the missing rows used to return
  // copies of the next stored row.
  private static final String SHEET_MISSING_ROWS =
      String.format(
          BP_SHEET,
          "<dimension ref=\"A1:B8\"/>"
              + "<sheetData>"
              + "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>"
              + "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>2</v></c><c r=\"B2\"><v>10</v></c></row>"
              + "<row r=\"5\"><c r=\"A5\" t=\"s\"><v>3</v></c><c r=\"B5\"><v>20</v></c></row>"
              + "<row r=\"7\"><c r=\"A7\" s=\"0\"/></row>"
              + "<row r=\"8\"><c r=\"A8\" t=\"s\"><v>4</v></c><c r=\"B8\"><v>30</v></c></row>"
              + "</sheetData>");

  private static final String SHEET_INLINE_STRINGS =
      String.format(
          BP_SHEET,
          "<dimension ref=\"A1:B3\"/>"
              + "<sheetViews>"
              + "<sheetView tabSelected=\"1\" workbookViewId=\"0\" rightToLeft=\"false\">"
              + "<selection activeCell=\"C5\" sqref=\"C5\"/>"
              + "</sheetView>"
              + "</sheetViews>"
              + "<sheetFormatPr defaultRowHeight=\"15\"/>"
              + "<sheetData>"
              + "<row outlineLevel=\"0\" r=\"1\">"
              + "<c r=\"A1\" s=\"0\" t=\"inlineStr\"><is><t>Test1</t></is></c>"
              + "<c r=\"B1\" s=\"0\" t=\"inlineStr\"><is><t>Test2</t></is></c>"
              + "</row>"
              + "<row outlineLevel=\"0\" r=\"2\">"
              + "<c r=\"A2\" s=\"0\" t=\"inlineStr\"><is><t>value 1 1</t></is></c>"
              + "<c r=\"B2\" s=\"0\" t=\"inlineStr\"><is><t>value 2 1</t></is></c>"
              + "</row>"
              + "<row outlineLevel=\"0\" r=\"3\">"
              + "<c r=\"A3\" s=\"0\" t=\"inlineStr\"><is><t>value 1 2</t></is></c>"
              + "<c r=\"B3\" s=\"0\" t=\"inlineStr\"><is><t>value 2 2</t></is></c>"
              + "</row>"
              + "</sheetData>");

  private static final String SHEET_NO_USED_RANGE_SPECIFIED =
      String.format(
          BP_SHEET,
          "<dimension ref=\"A1\" />"
              + "<sheetViews>"
              + "<sheetView tabSelected=\"1\" workbookViewId=\"0\">"
              + "<selection/>"
              + "</sheetView>"
              + "</sheetViews>"
              + "<sheetFormatPr defaultRowHeight=\"12.750000\" customHeight=\"true\"/>"
              + "<sheetData>"
              + "<row r=\"2\">"
              + "<c r=\"A2\" s=\"9\" t=\"s\">"
              + "<v>0</v>"
              + "</c><c r=\"B2\" s=\"9\" t=\"s\">"
              + "<v>0</v>"
              + "</c><c r=\"C2\" s=\"9\" t=\"s\">"
              + "<v>1</v>"
              + "</c><c r=\"D2\" s=\"9\" t=\"s\">"
              + "<v>2</v>"
              + "</c><c r=\"E2\" s=\"9\" t=\"s\">"
              + "<v>3</v>"
              + "</c>"
              + "</row>"
              + "<row r=\"3\">"
              + "<c r=\"A3\" s=\"11\" t=\"s\">"
              + "<v>4</v>"
              + "</c><c r=\"B3\" s=\"11\" t=\"s\">"
              + "<v>4</v>"
              + "</c><c r=\"C3\" s=\"11\" t=\"s\">"
              + "<v>5</v>"
              + "</c><c r=\"D3\" s=\"12\">"
              + "<v>2623</v>"
              + "</c><c r=\"E3\" s=\"11\" t=\"s\">"
              + "<v>6</v>"
              + "</c>"
              + "</row>"
              + "</sheetData>");

  @Test
  void testNullDateCell() throws Exception {
    // cell had null value instead of being null
    final String sheetId = "1";
    final String sheetName = "Sheet 1";
    XSSFReader reader =
        mockXSSFReader(
            sheetId,
            SHEET_DATE_NO_V,
            mockSharedStringsTable("Some Date"),
            mockStylesTable(
                Collections.singletonMap(2, 165), Collections.singletonMap(165, "M/D/YYYY")));
    StaxPoiSheet spSheet = spy(new StaxPoiSheet(reader, sheetName, sheetId));
    doReturn(true).when(spSheet).isDateCell(any());
    IKCell cell = spSheet.getRow(1)[0];
    assertNotNull(cell);
    assertEquals(KCellType.DATE, cell.getType());
    cell = spSheet.getRow(2)[0];
    assertNull(cell, "cell must be null");
  }

  @Test
  void testEmptySheet() throws Exception {
    XSSFReader reader =
        mockXSSFReader(
            "sheet1", SHEET_EMPTY, mock(SharedStringsTable.class), mock(StylesTable.class));
    // check no exceptions
    StaxPoiSheet sheet = new StaxPoiSheet(reader, "empty", "sheet1");
    for (int j = 0; j < sheet.getRows(); j++) {
      sheet.getRow(j);
    }
  }

  @Test
  void testReadSameRow() throws Exception {
    IKSheet sheet1 = getSampleSheet();
    IKCell[] row = sheet1.getRow(3);
    assertEquals("Two", row[1].getValue());
    row = sheet1.getRow(3);
    assertEquals("Two", row[1].getValue());
  }

  @Test
  void testReadRowRA() throws Exception {
    IKSheet sheet1 = getSampleSheet();
    IKCell[] row = sheet1.getRow(4);
    assertEquals("Three", row[1].getValue());
    row = sheet1.getRow(2);
    assertEquals("One", row[1].getValue());
  }

  @Test
  void testReadEmptyRow() throws Exception {
    IKSheet sheet1 = getSampleSheet();
    IKCell[] row = sheet1.getRow(0);
    assertEquals(0, row.length, "empty row expected");
  }

  @Test
  void testReadCells() throws Exception {
    IKSheet sheet = getSampleSheet();

    IKCell cell = sheet.getCell(1, 2);
    assertEquals("One", cell.getValue());
    assertEquals(KCellType.LABEL, cell.getType());

    cell = sheet.getCell(2, 2);
    assertEquals(KCellType.DATE, cell.getType());
    assertEquals(new Date(1283817600000L), cell.getValue());

    cell = sheet.getCell(1, 3);
    assertEquals("Two", cell.getValue());
    assertEquals(KCellType.LABEL, cell.getType());
  }

  @Test
  void testReadData() throws Exception {
    IKSheet sheet1 = getSampleSheet();
    assertEquals(5, sheet1.getRows());

    IKCell[] row = sheet1.getRow(2);
    assertEquals(KCellType.LABEL, row[1].getType());
    assertEquals("One", row[1].getValue());
    assertEquals(KCellType.DATE, row[2].getType());
    assertEquals(new Date(1283817600000L), row[2].getValue());
    assertEquals(KCellType.NUMBER, row[3].getType());
    assertEquals(Double.valueOf("75"), row[3].getValue());
    assertEquals(KCellType.BOOLEAN, row[4].getType());
    assertEquals(Boolean.TRUE, row[4].getValue());
    assertEquals(KCellType.NUMBER_FORMULA, row[5].getType());
    assertEquals(Double.valueOf("75"), row[5].getValue());

    row = sheet1.getRow(3);
    assertEquals(KCellType.LABEL, row[1].getType());
    assertEquals("Two", row[1].getValue());
    assertEquals(KCellType.DATE, row[2].getType());
    assertEquals(new Date(1283904000000L), row[2].getValue());
    assertEquals(KCellType.NUMBER, row[3].getType());
    assertEquals(Double.valueOf("42"), row[3].getValue());
    assertEquals(KCellType.BOOLEAN, row[4].getType());
    assertEquals(Boolean.FALSE, row[4].getValue());
    assertEquals(KCellType.NUMBER_FORMULA, row[5].getType());
    assertEquals(Double.valueOf("117"), row[5].getValue());

    row = sheet1.getRow(4);
    assertEquals(KCellType.LABEL, row[1].getType());
    assertEquals("Three", row[1].getValue());
    assertEquals(KCellType.DATE, row[2].getType());
    assertEquals(new Date(1283990400000L), row[2].getValue());
    assertEquals(KCellType.NUMBER, row[3].getType());
    assertEquals(Double.valueOf("93"), row[3].getValue());
    assertEquals(KCellType.BOOLEAN, row[4].getType());
    assertEquals(Boolean.TRUE, row[4].getValue());
    assertEquals(KCellType.NUMBER_FORMULA, row[5].getType());
    assertEquals(Double.valueOf("210"), row[5].getValue());

    try {
      row = sheet1.getRow(5);
      fail("No out of bounds exception thrown when expected");
    } catch (ArrayIndexOutOfBoundsException e) {
      // OK!
    }
  }

  @Test
  void testMissingRowsAreEmptyNotCopiesOfNextRow() throws Exception {
    IKSheet sheet = getMissingRowsSheet();
    assertEquals(8, sheet.getRows());

    // rownr is 0-based, xlsx rows are 1-based
    assertEquals("Account", sheet.getRow(0)[0].getValue());
    assertEquals("A", sheet.getRow(1)[0].getValue());
    assertEquals(10.0, sheet.getRow(1)[1].getValue());

    // rows 3 and 4 are not stored: they must be empty, not a copy of row 5
    assertEquals(0, sheet.getRow(2).length, "missing row 3 must be empty");
    assertEquals(0, sheet.getRow(3).length, "missing row 4 must be empty");

    // row 5 is still read, exactly once
    IKCell[] row5 = sheet.getRow(4);
    assertEquals("B", row5[0].getValue());
    assertEquals(20.0, row5[1].getValue());

    // row 6 is missing, row 7 is stored without values
    assertEquals(0, sheet.getRow(5).length, "missing row 6 must be empty");
    IKCell[] row7 = sheet.getRow(6);
    assertTrue(
        row7.length == 0 || java.util.Arrays.stream(row7).allMatch(c -> c == null),
        "row 7 has no values");

    IKCell[] row8 = sheet.getRow(7);
    assertEquals("C", row8[0].getValue());
    assertEquals(30.0, row8[1].getValue());
  }

  @Test
  void testMissingRowsCountsMatchStoredDataRows() throws Exception {
    IKSheet sheet = getMissingRowsSheet();
    int dataRows = 0;
    for (int r = 1; r < sheet.getRows(); r++) {
      IKCell[] row = sheet.getRow(r);
      if (row.length > 0 && row[0] != null) {
        dataRows++;
      }
    }
    // only rows 2, 5 and 8 carry data
    assertEquals(3, dataRows);
  }

  @Test
  void testMissingRowThenRandomAccessBackwards() throws Exception {
    IKSheet sheet = getMissingRowsSheet();
    // stop in front of row 5 while asking for missing row 3...
    assertEquals(0, sheet.getRow(2).length);
    // ...then go back to row 2 (forces a reset) and forward again
    assertEquals("A", sheet.getRow(1)[0].getValue());
    assertEquals(0, sheet.getRow(3).length);
    assertEquals("B", sheet.getRow(4)[0].getValue());
    // and jump past the pending row directly
    IKSheet sheet2 = getMissingRowsSheet();
    assertEquals(0, sheet2.getRow(2).length);
    assertEquals("C", sheet2.getRow(7)[0].getValue());
  }

  private StaxPoiSheet getMissingRowsSheet() throws Exception {
    String sheetId = "sheet1";
    XSSFReader reader =
        mockXSSFReader(
            sheetId,
            SHEET_MISSING_ROWS,
            mockSharedStringsTable("Account", "Value", "A", "B", "C"),
            mockStylesTable(Collections.emptyMap(), Collections.<Integer, String>emptyMap()));
    return new StaxPoiSheet(reader, "Sheet 1", sheetId);
  }

  private StaxPoiSheet getSampleSheet() throws Exception {
    String sheetId = "sheet1";
    XSSFReader reader =
        mockXSSFReader(
            sheetId,
            SHEET_1,
            mockSharedStringsTable(
                "Col1Label",
                "Col2Date",
                "Col3Number",
                "Col4Boolean",
                "Col5NumFormula",
                "One",
                "Two",
                "Three"),
            mockStylesTable(
                Collections.singletonMap(1, 14), Collections.<Integer, String>emptyMap()));
    return new StaxPoiSheet(reader, "Sheet 1", sheetId);
  }

  private XSSFReader mockXSSFReader(
      final String sheetId,
      final String sheetContent,
      final SharedStringsTable sst,
      final StylesTable styles)
      throws Exception {
    XSSFReader reader = mock(XSSFReader.class);
    when(reader.getSharedStringsTable()).thenReturn(sst);
    when(reader.getStylesTable()).thenReturn(styles);
    when(reader.getSheet(sheetId))
        .thenAnswer(
            (Answer<InputStream>)
                invocation -> IOUtils.toInputStream(sheetContent, StandardCharsets.UTF_8));
    return reader;
  }

  private StylesTable mockStylesTable(
      final Map<Integer, Integer> styleToNumFmtId, final Map<Integer, String> numFmts) {
    StylesTable styles = mock(StylesTable.class);
    when(styles.getCellXfAt(any(Integer.class)))
        .then(
            (Answer<CTXf>)
                invocation -> {
                  int style = (int) invocation.getArguments()[0];
                  Integer numFmtId = styleToNumFmtId.get(style);
                  if (numFmtId != null) {
                    CTXf ctxf = CTXf.Factory.newInstance();
                    ctxf.setNumFmtId(numFmtId);
                    return ctxf;
                  } else {
                    return null;
                  }
                });
    when(styles.getNumberFormatAt(any(Short.class)))
        .then((Answer<String>) invocation -> numFmts.get(invocation.getArguments()[0]));
    return styles;
  }

  private SharedStringsTable mockSharedStringsTable(String... strings) {
    SharedStringsTable sst = new SharedStringsTable();
    for (String str : strings) {
      XSSFRichTextString rts = new XSSFRichTextString(str);
      sst.addSharedStringItem(rts);
    }
    return sst;
  }

  @Test
  void testInlineString() throws Exception {
    final String sheetId = "1";
    final String sheetName = "Sheet 1";
    XSSFReader reader =
        mockXSSFReader(
            sheetId, SHEET_INLINE_STRINGS, mock(SharedStringsTable.class), mock(StylesTable.class));
    StaxPoiSheet spSheet = new StaxPoiSheet(reader, sheetName, sheetId);
    IKCell[] rowCells = spSheet.getRow(0);
    assertEquals("Test1", rowCells[0].getValue());
    assertEquals(KCellType.STRING_FORMULA, rowCells[0].getType());
    assertEquals("Test2", rowCells[1].getValue());
    assertEquals(KCellType.STRING_FORMULA, rowCells[1].getType());
    rowCells = spSheet.getRow(1);
    assertEquals("value 1 1", rowCells[0].getValue());
    assertEquals(KCellType.STRING_FORMULA, rowCells[0].getType());
    assertEquals("value 2 1", rowCells[1].getValue());
    assertEquals(KCellType.STRING_FORMULA, rowCells[1].getType());
    rowCells = spSheet.getRow(2);
    assertEquals("value 1 2", rowCells[0].getValue());
    assertEquals(KCellType.STRING_FORMULA, rowCells[0].getType());
    assertEquals("value 2 2", rowCells[1].getValue());
    assertEquals(KCellType.STRING_FORMULA, rowCells[1].getType());
  }

  // An inline string cell whose text is empty (e.g. <is><t></t></is>) must be read as an empty
  // value in its own column, and must NOT swallow the content of the following cell. This is what
  // the streaming Excel writer produces for empty string fields; a broken reader shifted every
  // column after the empty one to the left.
  private static final String SHEET_INLINE_EMPTY_CELL =
      String.format(
          BP_SHEET,
          "<dimension ref=\"A1:D2\"/>"
              + "<sheetData>"
              + "<row r=\"1\">"
              + "<c r=\"A1\" t=\"inlineStr\"><is><t>colA</t></is></c>"
              + "<c r=\"B1\" t=\"inlineStr\"><is><t>colB</t></is></c>"
              + "<c r=\"C1\" t=\"inlineStr\"><is><t>colC</t></is></c>"
              + "<c r=\"D1\" t=\"inlineStr\"><is><t>colD</t></is></c>"
              + "</row>"
              + "<row r=\"2\">"
              + "<c r=\"A2\" t=\"inlineStr\"><is><t>valA</t></is></c>"
              + "<c r=\"B2\" t=\"inlineStr\"><is><t></t></is></c>"
              + "<c r=\"C2\" t=\"inlineStr\"><is><t>valC</t></is></c>"
              + "<c r=\"D2\" t=\"inlineStr\"><is><t>valD</t></is></c>"
              + "</row>"
              + "</sheetData>");

  @Test
  void testInlineStringEmptyCellDoesNotShiftColumns() throws Exception {
    final String sheetId = "1";
    final String sheetName = "Sheet 1";
    XSSFReader reader =
        mockXSSFReader(
            sheetId,
            SHEET_INLINE_EMPTY_CELL,
            mock(SharedStringsTable.class),
            mock(StylesTable.class));
    StaxPoiSheet spSheet = new StaxPoiSheet(reader, sheetName, sheetId);

    IKCell[] row = spSheet.getRow(1);
    // The empty cell (colB) must keep its column; colC/colD must not shift left.
    assertEquals("valA", row[0].getValue());
    assertEquals("", row[1].getValue(), "empty inline string cell must be an empty value in colB");
    assertEquals("valC", row[2].getValue(), "colC must not be shifted into colB");
    assertEquals("valD", row[3].getValue());
  }

  // The row and column bounds of all cells in the worksheet are specified in ref attribute of
  // Dimension tag in sheet
  // xml
  // But ref can be present as range: <dimension ref="A1:C2"/> or as just one start cell: <dimension
  // ref="A1"/>.
  // Below tests to validate correct work for such cases
  @Test
  void testNoUsedRangeSpecified() throws Exception {
    final String sheetId = "1";
    final String sheetName = "Sheet 1";
    SharedStringsTable sharedStringsTableMock =
        mockSharedStringsTable(
            "Report ID",
            "Report ID",
            "Approval Status",
            "Total Report Amount",
            "Policy",
            "ReportIdValue_1",
            "ReportIdValue_1",
            "ApprovalStatusValue_1",
            "PolicyValue_1");
    XSSFReader reader =
        mockXSSFReader(
            sheetId,
            SHEET_NO_USED_RANGE_SPECIFIED,
            sharedStringsTableMock,
            mock(StylesTable.class));
    StaxPoiSheet spSheet = new StaxPoiSheet(reader, sheetName, sheetId);
    // The first row is empty - it should have empty rowCells
    IKCell[] rowCells = spSheet.getRow(0);
    assertEquals(0, rowCells.length);
    // The second row - is the header - just skip it
    rowCells = spSheet.getRow(1);
    assertEquals(0, rowCells.length);
    // The row3 - is the first row with data - validating it
    rowCells = spSheet.getRow(2);
    assertEquals(KCellType.LABEL, rowCells[0].getType());
    assertEquals("ReportIdValue_1", rowCells[0].getValue());
    assertEquals(KCellType.LABEL, rowCells[1].getType());
    assertEquals("ReportIdValue_1", rowCells[1].getValue());
    assertEquals(KCellType.LABEL, rowCells[2].getType());
    assertEquals("ApprovalStatusValue_1", rowCells[2].getValue());
    assertEquals(KCellType.NUMBER, rowCells[3].getType());
    assertEquals(2623.0, rowCells[3].getValue());
    assertEquals(KCellType.LABEL, rowCells[4].getType());
    assertEquals("PolicyValue_1", rowCells[4].getValue());
  }
}
