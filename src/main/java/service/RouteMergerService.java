package service;

import model.DeliveryItem;
import model.RoutePoint;
import model.RouteSheet;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.RegionUtil;
import org.apache.poi.xssf.usermodel.XSSFRichTextString;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RouteMergerService {

    private static final String FONT_NAME = "Arial";

    public String buildOutputFileName(List<RouteSheet> sheets) {
        if (sheets == null || sheets.isEmpty()) return "Маршрутный_лист.xlsx";
        RouteSheet first = sheets.get(0);

        List<String> routeNumbers = new ArrayList<>();
        Pattern p = Pattern.compile("№\\s*[А-Яа-яA-Za-z-]*?(\\d+)");
        for (RouteSheet s : sheets) {
            if (s.getTitle() == null) continue;
            Matcher m = p.matcher(s.getTitle());
            while (m.find()) {
                String num = m.group(1);
                if (!routeNumbers.contains(num)) {
                    routeNumbers.add(num);
                }
            }
        }
        String numbersPart = routeNumbers.isEmpty() ? "" : "(" + String.join(", ", routeNumbers) + ") ";
        String driverPart = (first.getDriver() != null ? first.getDriver() : "Без_водителя")
                .replaceAll("[\\\\/:*?\"<>|]", "").trim();

        String rawDate = (first.getStartTime() != null && !first.getStartTime().isEmpty())
                ? first.getStartTime() : first.getEndTime();
        String datePart = "";
        if (rawDate != null && !rawDate.isEmpty()) {
            datePart = " " + rawDate.split("\\s+")[0].replaceAll("[\\\\/:*?\"<>|]", ".");
        }
        return (numbersPart + driverPart + datePart).trim() + ".xlsx";
    }
    public double mergeAndSave(List<RouteSheet> sheets, List<File> sourceFiles, File outputFile,
                               boolean optimizeRoute, boolean prioritizeDeadlines,
                               String warehouseAddress) throws Exception {
        if (sheets == null || sheets.isEmpty()) return 0.0;

        RouteSheet firstSheet = sheets.get(0);
        StringBuilder titleBuilder = new StringBuilder(firstSheet.getTitle().trim());
        for (int i = 1; i < sheets.size(); i++) {
            String extraTitle = sheets.get(i).getTitle().replace("Маршрутный лист", "").trim();
            if (!extraTitle.isEmpty()) {
                titleBuilder.append(", ").append(extraTitle);
            }
        }
        String mergedTitle = titleBuilder.toString();

        Map<String, RoutePoint> groupedPoints = new LinkedHashMap<>();
        for (RouteSheet s : sheets) {
            addPointsToMap(groupedPoints, s.getPoints());
        }

        List<RoutePoint> finalPoints = RouteOptimizer.optimize(
                new ArrayList<>(groupedPoints.values()), optimizeRoute, prioritizeDeadlines, warehouseAddress
        );

        double calculatedTotalSum = 0.0;

        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("Маршрутный лист");
            sheet.getPrintSetup().setLandscape(true);
            sheet.setFitToPage(true);
            sheet.getPrintSetup().setFitWidth((short) 1);

            sheet.setMargin(Sheet.LeftMargin, 0.25);
            sheet.setMargin(Sheet.RightMargin, 0.25);
            sheet.setMargin(Sheet.TopMargin, 0.25);
            sheet.setMargin(Sheet.BottomMargin, 0.25);

            int barcodeCount = (sourceFiles != null) ? sourceFiles.size() : 0;
            for (int i = 0; i < barcodeCount; i++) {
                copyBarcodeFromSource(sourceFiles.get(i), workbook, sheet, i * 4);
            }

            CellStyle titleStyle = createStyle(workbook, 13, true, HorizontalAlignment.LEFT, false, false);
            CellStyle metaLabelStyle = createStyle(workbook, 9, false, HorizontalAlignment.LEFT, false, false);
            CellStyle metaValueStyle = createStyle(workbook, 9, true, HorizontalAlignment.LEFT, false, false);
            CellStyle planLabelBorderStyle = createStyle(workbook, 9, false, HorizontalAlignment.LEFT, true, false);
            CellStyle planHeaderStyle = createStyle(workbook, 9, false, HorizontalAlignment.CENTER, true, false);
            CellStyle planTimeStyle = createStyle(workbook, 9, true, HorizontalAlignment.CENTER, true, false);

            CellStyle headerStyle = createStyle(workbook, 11, true, HorizontalAlignment.CENTER, true, true);
            CellStyle cellLeftStyle = createStyle(workbook, 11, false, HorizontalAlignment.LEFT, true, true);
            CellStyle cellCenterStyle = createStyle(workbook, 11, false, HorizontalAlignment.CENTER, true, true);

            Font regularOrderFont = workbook.createFont();
            regularOrderFont.setFontName(FONT_NAME);
            regularOrderFont.setFontHeightInPoints((short) 11);

            Font boldOrderFont = workbook.createFont();
            boldOrderFont.setFontName(FONT_NAME);
            boldOrderFont.setFontHeightInPoints((short) 11);
            boldOrderFont.setBold(true);

            CellStyle amountStyle = createStyle(workbook, 11, false, HorizontalAlignment.RIGHT, true, true);
            amountStyle.setDataFormat(workbook.createDataFormat().getFormat("#,##0.00"));

            CellStyle totalLabelStyle = createStyle(workbook, 11, true, HorizontalAlignment.RIGHT, false, false);
            CellStyle totalValueStyle = createStyle(workbook, 11, true, HorizontalAlignment.RIGHT, true, false);
            totalValueStyle.setBorderTop(BorderStyle.MEDIUM);
            totalValueStyle.setBorderBottom(BorderStyle.MEDIUM);
            totalValueStyle.setBorderLeft(BorderStyle.MEDIUM);
            totalValueStyle.setBorderRight(BorderStyle.MEDIUM);
            totalValueStyle.setDataFormat(workbook.createDataFormat().getFormat("#,##0.00"));
            int topEmptyRows = Math.max(7, barcodeCount * 4 - 1);
            for (int i = 0; i < topEmptyRows; i++) {
                Row r = sheet.createRow(i);
                r.setHeightInPoints((i % 4 == 3) ? 12 : 15);
            }

            int titleRowIdx = topEmptyRows;
            Row titleRow = sheet.createRow(titleRowIdx);
            titleRow.setHeightInPoints(21);
            Cell titleCell = titleRow.createCell(0);
            titleCell.setCellValue(mergedTitle);
            titleCell.setCellStyle(titleStyle);
            CellRangeAddress titleRegion = new CellRangeAddress(titleRowIdx, titleRowIdx, 0, 8);
            sheet.addMergedRegion(titleRegion);
            RegionUtil.setBorderBottom(BorderStyle.MEDIUM, titleRegion, sheet);

            sheet.createRow(titleRowIdx + 1).setHeightInPoints(4);

            Row rMeta1 = sheet.createRow(titleRowIdx + 2);
            rMeta1.setHeightInPoints(14);
            setCell(rMeta1, 0, "Транспорт:", metaLabelStyle);
            sheet.addMergedRegion(new CellRangeAddress(titleRowIdx + 2, titleRowIdx + 2, 0, 1));
            setCell(rMeta1, 2, firstSheet.getTransport(), metaValueStyle);
            setCell(rMeta1, 3, "Приоритет:", metaLabelStyle);
            setCell(rMeta1, 4, "Средний", metaValueStyle);
            setCell(rMeta1, 7, "План", planHeaderStyle);
            setCell(rMeta1, 8, "Факт", planHeaderStyle);

            Row rMeta2 = sheet.createRow(titleRowIdx + 3);
            rMeta2.setHeightInPoints(14);
            setCell(rMeta2, 0, "Водитель:", metaLabelStyle);
            sheet.addMergedRegion(new CellRangeAddress(titleRowIdx + 3, titleRowIdx + 3, 0, 1));
            setCell(rMeta2, 2, firstSheet.getDriver(), metaValueStyle);
            setCell(rMeta2, 3, "Экспедитор:", metaLabelStyle);
            setCell(rMeta2, 6, "Начало рейса:", planLabelBorderStyle);
            setCell(rMeta2, 7, firstSheet.getStartTime(), planTimeStyle);
            setCell(rMeta2, 8, firstSheet.getStartTime(), planTimeStyle);

            Row rMeta3 = sheet.createRow(titleRowIdx + 4);
            rMeta3.setHeightInPoints(14);
            setCell(rMeta3, 0, "Склады погрузки:", metaLabelStyle);
            sheet.addMergedRegion(new CellRangeAddress(titleRowIdx + 4, titleRowIdx + 4, 0, 1));
            setCell(rMeta3, 2, sheets.size() > 1 ? "Основной, Розница" : "Основной", metaValueStyle);
            setCell(rMeta3, 6, "Окончание рейса:", planLabelBorderStyle);
            setCell(rMeta3, 7, firstSheet.getEndTime(), planTimeStyle);
            setCell(rMeta3, 8, firstSheet.getEndTime(), planTimeStyle);

            sheet.createRow(titleRowIdx + 5).setHeightInPoints(6);

            int tableStartRow = titleRowIdx + 6;
            int excelHeaderRowNum = tableStartRow + 1;
            sheet.setRepeatingRows(CellRangeAddress.valueOf(excelHeaderRowNum + ":" + excelHeaderRowNum));

            Row headerRow = sheet.createRow(tableStartRow);
            headerRow.setHeightInPoints(26);
            String[] headers = {
                    "№", "Адрес", "Дополнительная информация", "Получатель",
                    "Менеджер", "Прим", "Распоряжения", "Согл-ие", "Сумма"
            };
            for (int i = 0; i < headers.length; i++) {
                setCell(headerRow, i, headers[i], headerStyle);
            }

            int[] colWidths = {1400, 14500, 14000, 11000, 5800, 2800, 12500, 4200, 5800};
            for (int i = 0; i < colWidths.length; i++) {
                sheet.setColumnWidth(i, colWidths[i]);
            }

            int currentRowIdx = tableStartRow + 1;
            int pointNumber = 1;

            for (RoutePoint point : finalPoints) {
                List<DeliveryItem> items = point.getItems();
                if (items.isEmpty()) continue;

                int firstItemRow = currentRowIdx;

                for (int i = 0; i < items.size(); i++) {
                    DeliveryItem item = items.get(i);
                    Row row = sheet.createRow(currentRowIdx);

                    Cell c0 = row.createCell(0);
                    Cell c1 = row.createCell(1);
                    if (i == 0) {
                        c0.setCellValue(pointNumber);
                        c1.setCellValue(point.getAddress());
                    }
                    c0.setCellStyle(cellCenterStyle);
                    c1.setCellStyle(cellLeftStyle);

                    setCell(row, 2, item.getAdditionalInfo(), cellLeftStyle);
                    setCell(row, 3, item.getRecipient(), cellLeftStyle);
                    setCell(row, 4, item.getManager(), cellLeftStyle);
                    setCell(row, 5, item.getNote(), cellLeftStyle);
                    setOrderCellWithBoldNumber(row, 6, item.getOrderNumber(), cellLeftStyle, regularOrderFont, boldOrderFont);
                    setCell(row, 7, item.getAgreement(), cellCenterStyle);

                    Cell c8 = row.createCell(8);
                    if (item.getAmount() > 0) {
                        c8.setCellValue(item.getAmount());
                        calculatedTotalSum += item.getAmount();
                    }
                    c8.setCellStyle(amountStyle);

                    row.setHeightInPoints(calculateCompactRowHeight(point.getAddress(), items.size(), item));
                    currentRowIdx++;
                }

                int lastItemRow = currentRowIdx - 1;
                if (lastItemRow > firstItemRow) {
                    sheet.addMergedRegion(new CellRangeAddress(firstItemRow, lastItemRow, 0, 0));
                    sheet.addMergedRegion(new CellRangeAddress(firstItemRow, lastItemRow, 1, 1));
                }

                for (int idx = 0; idx < items.size(); idx++) {
                    if ("MERGED_SUB".equals(items.get(idx).getDisplayAmount())) {
                        int subRow = firstItemRow + idx;
                        int parentRow = subRow - 1;
                        while (parentRow > firstItemRow && "MERGED_SUB".equals(items.get(parentRow - firstItemRow).getDisplayAmount())) {
                            parentRow--;
                        }
                        if (idx == items.size() - 1 || !"MERGED_SUB".equals(items.get(idx + 1).getDisplayAmount())) {
                            for (int col : new int[]{2, 3, 4, 5, 6, 7}) {
                                sheet.addMergedRegion(new CellRangeAddress(parentRow, subRow, col, col));
                            }
                        }
                    }
                }
                pointNumber++;
            }

            if (currentRowIdx > tableStartRow + 1) {
                CellRangeAddress tableBox = new CellRangeAddress(tableStartRow, currentRowIdx - 1, 0, 8);
                RegionUtil.setBorderTop(BorderStyle.MEDIUM, tableBox, sheet);
                RegionUtil.setBorderBottom(BorderStyle.MEDIUM, tableBox, sheet);
                RegionUtil.setBorderLeft(BorderStyle.MEDIUM, tableBox, sheet);
                RegionUtil.setBorderRight(BorderStyle.MEDIUM, tableBox, sheet);
            }

            Row totalRow = sheet.createRow(currentRowIdx);
            totalRow.setHeightInPoints(22);
            setCell(totalRow, 7, "Итого:", totalLabelStyle);

            Cell totalValCell = totalRow.createCell(8);
            int firstDataRowExcel = tableStartRow + 2;
            int lastDataRowExcel = currentRowIdx;
            if (lastDataRowExcel >= firstDataRowExcel) {
                totalValCell.setCellFormula("SUM(I" + firstDataRowExcel + ":I" + lastDataRowExcel + ")");
            } else {
                totalValCell.setCellValue(0.0);
            }
            totalValCell.setCellStyle(totalValueStyle);

            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            evaluator.evaluateAll();
            workbook.setForceFormulaRecalculation(true);

            float totalSheetHeight = 0f;
            for (int r = 0; r <= currentRowIdx; r++) {
                Row rowObj = sheet.getRow(r);
                if (rowObj != null) {
                    totalSheetHeight += rowObj.getHeightInPoints();
                }
            }
            sheet.getPrintSetup().setFitHeight((short) (totalSheetHeight <= 720f ? 1 : 0));

            try (FileOutputStream fos = new FileOutputStream(outputFile)) {
                workbook.write(fos);
            }
        }
        return calculatedTotalSum;
    }

    private void setOrderCellWithBoldNumber(Row row, int col, String text, CellStyle style, Font regularFont, Font boldFont) {
        Cell cell = row.createCell(col);
        cell.setCellStyle(style);
        if (text == null || text.isEmpty()) {
            cell.setCellValue("");
            return;
        }
        XSSFRichTextString richText = new XSSFRichTextString(text);
        richText.applyFont(regularFont);
        Matcher m = Pattern.compile("[А-Яа-яA-Za-z]{1,6}-\\d+").matcher(text);
        while (m.find()) {
            richText.applyFont(m.start(), m.end(), boldFont);
        }
        cell.setCellValue(richText);
    }

    private void copyBarcodeFromSource(File sourceFile, Workbook targetWb, Sheet targetSheet, int startRow) {
        if (sourceFile == null || !sourceFile.exists()) return;
        try (FileInputStream fis = new FileInputStream(sourceFile);
             Workbook srcWb = WorkbookFactory.create(fis)) {
            List<? extends PictureData> pictures = srcWb.getAllPictures();
            if (!pictures.isEmpty()) {
                PictureData pic = pictures.get(0);
                int picIdx = targetWb.addPicture(pic.getData(), pic.getPictureType());
                CreationHelper helper = targetWb.getCreationHelper();
                Drawing<?> drawing = targetSheet.createDrawingPatriarch();
                ClientAnchor anchor = helper.createClientAnchor();
                anchor.setCol1(6);
                anchor.setRow1(startRow);
                anchor.setCol2(9);
                anchor.setRow2(startRow + 3);
                drawing.createPicture(anchor, picIdx);
            }
        } catch (Exception ignored) {
        }
    }

    private float calculateCompactRowHeight(String address, int totalItemsInPoint, DeliveryItem item) {
        int linesAddInfoTotal = countLines(item.getAdditionalInfo(), 43);
        int linesAddInfoPerRow = Math.max(1, (int) Math.ceil((double) linesAddInfoTotal / totalItemsInPoint));
        int linesAddrTotal = countLines(address, 45);
        int linesAddrPerRow = Math.max(1, (int) Math.ceil((double) linesAddrTotal / totalItemsInPoint));
        int linesRecip = countLines(item.getRecipient(), 34);
        int linesOrder = countLines(item.getOrderNumber(), 38);

        int maxLines = Math.max(1, Math.max(linesAddInfoPerRow, Math.max(linesAddrPerRow, Math.max(linesRecip, linesOrder))));
        return maxLines * 14.8f + 6.0f;
    }

    private int countLines(String text, int charsPerLine) {
        if (text == null || text.isEmpty()) return 1;
        String[] paragraphs = text.split("\\n");
        int totalLines = 0;
        for (String p : paragraphs) {
            totalLines += Math.max(1, (int) Math.ceil((double) p.length() / charsPerLine));
        }
        return totalLines;
    }

    private void setCell(Row row, int col, String value, CellStyle style) {
        Cell cell = row.createCell(col);
        cell.setCellValue(value != null ? value : "");
        cell.setCellStyle(style);
    }

    private void addPointsToMap(Map<String, RoutePoint> map, Iterable<RoutePoint> points) {
        for (RoutePoint point : points) {
            String norm = point.getAddress().toLowerCase().replace("  ", " ").trim();
            String key = norm.isEmpty() ? "NO_ADDRESS_" + System.nanoTime() : norm;
            RoutePoint existing = map.get(key);
            if (existing == null) {
                RoutePoint copy = new RoutePoint(point.getAddress());
                for (DeliveryItem item : point.getItems()) {
                    copy.addItem(item);
                }
                map.put(key, copy);
            } else {
                for (DeliveryItem item : point.getItems()) {
                    existing.addItem(item);
                }
            }
        }
    }

    private CellStyle createStyle(Workbook wb, int fontSize, boolean bold, HorizontalAlignment align, boolean border, boolean wrap) {
        CellStyle style = wb.createCellStyle();
        Font font = wb.createFont();
        font.setFontName(FONT_NAME);
        font.setFontHeightInPoints((short) fontSize);
        font.setBold(bold);
        font.setColor(IndexedColors.BLACK.getIndex());
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.WHITE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(align);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setWrapText(wrap);
        if (border) {
            style.setBorderTop(BorderStyle.THIN);
            style.setBorderBottom(BorderStyle.THIN);
            style.setBorderLeft(BorderStyle.THIN);
            style.setBorderRight(BorderStyle.THIN);
        }
        return style;
    }
}
