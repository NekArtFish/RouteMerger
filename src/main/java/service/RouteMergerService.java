package service;

import model.DeliveryItem;
import model.RoutePoint;
import model.RouteSheet;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.ss.util.RegionUtil;
import org.apache.poi.xssf.usermodel.XSSFRichTextString;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STSheetViewType;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RouteMergerService {

    private static final String FONT_NAME = "Arial";

    public static class MergeResult {
        public final double totalSum;
        public final double cashOnDeliverySum;
        public final boolean slightlyOverOnePage;
        public final String yandexMapUrl;
        public final List<String> rowAuditLines;

        public MergeResult(double totalSum, double cashOnDeliverySum, boolean slightlyOverOnePage,
                           String yandexMapUrl, List<String> rowAuditLines) {
            this.totalSum = totalSum;
            this.cashOnDeliverySum = cashOnDeliverySum;
            this.slightlyOverOnePage = slightlyOverOnePage;
            this.yandexMapUrl = yandexMapUrl;
            this.rowAuditLines = rowAuditLines;
        }
    }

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
                if (!routeNumbers.contains(num)) routeNumbers.add(num);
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
    public MergeResult mergeAndSave(List<RouteSheet> sheets, List<File> sourceFiles, File outputFile,
                                    boolean optimizeRoute, boolean prioritizeDeadlines,
                                    String warehouseAddress, int headerFontSize, int tableFontSize,
                                    String density, boolean pageLayoutView,
                                    boolean stripDocPrefix, boolean fitToOnePage) throws Exception {
        if (sheets == null || sheets.isEmpty()) {
            return new MergeResult(0.0, 0.0, false, null, new ArrayList<>());
        }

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
        String yandexMapUrl = RouteOptimizer.buildYandexMultiRouteUrl(finalPoints, warehouseAddress);

        boolean hasAnyNote = false;
        int maxManagerLen = 8;
        int maxAgreementLen = 7;

        for (RoutePoint pt : finalPoints) {
            for (DeliveryItem it : pt.getItems()) {
                if (it.getNote() != null && !it.getNote().trim().isEmpty()) hasAnyNote = true;
                if (it.getManager() != null) {
                    for (String line : it.getManager().split("\\n")) {
                        maxManagerLen = Math.max(maxManagerLen, line.trim().length());
                    }
                }
                if (it.getAgreement() != null) {
                    for (String line : it.getAgreement().split("\\n")) {
                        maxAgreementLen = Math.max(maxAgreementLen, line.trim().length());
                    }
                }
            }
        }

        boolean showNoteCol = hasAnyNote;
        List<String> headerList = new ArrayList<>();
        headerList.add("№");
        headerList.add("Адрес");
        headerList.add("Дополнительная информация");
        headerList.add("Получатель");
        int idxManager = headerList.size();
        headerList.add("Менеджер");
        int idxNote = showNoteCol ? headerList.size() : -1;
        if (showNoteCol) headerList.add("Прим");
        int idxOrder = headerList.size();
        headerList.add("Распоряжения");
        int idxAgreement = headerList.size();
        headerList.add("Согл-ие");
        int idxAmount = headerList.size();
        headerList.add("Сумма");
        int idxCheck = headerList.size();
        headerList.add("✓");
        int lastColIdx = headerList.size() - 1;
        double calculatedTotalSum = 0.0;
        double cashOnDeliverySum = 0.0;
        List<String> rowAuditLines = new ArrayList<>();

        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("Маршрутный лист");
            sheet.getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);
            sheet.getPrintSetup().setLandscape(true);

            if (pageLayoutView && sheet instanceof XSSFSheet) {
                XSSFSheet xSheet = (XSSFSheet) sheet;
                if (xSheet.getCTWorksheet().getSheetViews() != null
                        && xSheet.getCTWorksheet().getSheetViews().sizeOfSheetViewArray() > 0) {
                    xSheet.getCTWorksheet().getSheetViews().getSheetViewArray(0)
                            .setView(STSheetViewType.PAGE_LAYOUT);
                }
            }

            sheet.setMargin(Sheet.LeftMargin, 0.15);
            sheet.setMargin(Sheet.RightMargin, 0.15);
            sheet.setMargin(Sheet.TopMargin, 0.15);
            sheet.setMargin(Sheet.BottomMargin, 0.15);

            int barcodeCount = (sourceFiles != null) ? sourceFiles.size() : 0;
            for (int i = 0; i < barcodeCount; i++) {
                copyBarcodeFromSource(sourceFiles.get(i), workbook, sheet, i * 4, Math.max(4, lastColIdx - 2), lastColIdx + 1);
            }

            int indent = "Компактно".equals(density) ? 0 : 1;

            CellStyle titleStyle = createStyle(workbook, headerFontSize + 3, true, HorizontalAlignment.LEFT, false, false, 0);
            CellStyle metaLabelStyle = createStyle(workbook, headerFontSize, false, HorizontalAlignment.LEFT, false, false, 0);
            CellStyle metaValueStyle = createStyle(workbook, headerFontSize, true, HorizontalAlignment.LEFT, false, false, 0);
            CellStyle planLabelBorderStyle = createStyle(workbook, headerFontSize, false, HorizontalAlignment.LEFT, true, false, 1);
            CellStyle planHeaderStyle = createStyle(workbook, headerFontSize, true, HorizontalAlignment.CENTER, true, false, 0);
            CellStyle planTimeStyle = createStyle(workbook, headerFontSize, true, HorizontalAlignment.CENTER, true, false, 0);

            CellStyle headerStyle = createStyle(workbook, tableFontSize, true, HorizontalAlignment.CENTER, true, true, 0);
            CellStyle cellLeftStyle = createStyle(workbook, tableFontSize, false, HorizontalAlignment.LEFT, true, true, indent);
            CellStyle cellCenterStyle = createStyle(workbook, tableFontSize, false, HorizontalAlignment.CENTER, true, true, 0);
            CellStyle pointNumStyle = createStyle(workbook, tableFontSize + 1, true, HorizontalAlignment.CENTER, true, true, 0);
            CellStyle checkBoxStyle = createStyle(workbook, tableFontSize + 5, false, HorizontalAlignment.CENTER, true, true, 0);

            Font regularTableFont = workbook.createFont();
            regularTableFont.setFontName(FONT_NAME);
            regularTableFont.setFontHeightInPoints((short) tableFontSize);

            Font boldTableFont = workbook.createFont();
            boldTableFont.setFontName(FONT_NAME);
            boldTableFont.setFontHeightInPoints((short) tableFontSize);
            boldTableFont.setBold(true);

            CellStyle amountStyle = createStyle(workbook, tableFontSize, true, HorizontalAlignment.RIGHT, true, true, 0);
            amountStyle.setDataFormat(workbook.createDataFormat().getFormat("#,##0.00"));

            CellStyle codInlineStyle = createStyle(workbook, tableFontSize + 1, true, HorizontalAlignment.RIGHT, false, false, 0);
            CellStyle totalLabelStyle = createStyle(workbook, tableFontSize + 1, true, HorizontalAlignment.RIGHT, false, false, 0);
            CellStyle totalValueStyle = createStyle(workbook, tableFontSize + 1, true, HorizontalAlignment.RIGHT, true, false, 0);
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

            float metaRowHeight = Math.max(15f, headerFontSize * 1.55f);

            int titleRowIdx = topEmptyRows;
            Row titleRow = sheet.createRow(titleRowIdx);
            titleRow.setHeightInPoints((headerFontSize + 3) * 1.65f);
            Cell titleCell = titleRow.createCell(0);
            titleCell.setCellValue(mergedTitle);
            titleCell.setCellStyle(titleStyle);
            CellRangeAddress titleRegion = new CellRangeAddress(titleRowIdx, titleRowIdx, 0, lastColIdx);
            sheet.addMergedRegion(titleRegion);
            RegionUtil.setBorderBottom(BorderStyle.MEDIUM, titleRegion, sheet);

            sheet.createRow(titleRowIdx + 1).setHeightInPoints(4);

            Row rMeta1 = sheet.createRow(titleRowIdx + 2);
            rMeta1.setHeightInPoints(metaRowHeight);
            setCell(rMeta1, 0, "Транспорт:", metaLabelStyle);
            sheet.addMergedRegion(new CellRangeAddress(titleRowIdx + 2, titleRowIdx + 2, 0, 1));
            setCell(rMeta1, 2, firstSheet.getTransport(), metaValueStyle);
            setCell(rMeta1, 3, "Приоритет:", metaLabelStyle);
            setCell(rMeta1, 4, "Средний", metaValueStyle);
            setCell(rMeta1, idxAmount - 1, "План", planHeaderStyle);
            setCell(rMeta1, idxAmount, "Факт", planHeaderStyle);

            Row rMeta2 = sheet.createRow(titleRowIdx + 3);
            rMeta2.setHeightInPoints(metaRowHeight);
            setCell(rMeta2, 0, "Водитель:", metaLabelStyle);
            sheet.addMergedRegion(new CellRangeAddress(titleRowIdx + 3, titleRowIdx + 3, 0, 1));
            setCell(rMeta2, 2, firstSheet.getDriver(), metaValueStyle);
            setCell(rMeta2, 3, "Экспедитор:", metaLabelStyle);
            setCell(rMeta2, idxAmount - 2, "Начало рейса:", planLabelBorderStyle);
            setCell(rMeta2, idxAmount - 1, firstSheet.getStartTime(), planTimeStyle);
            setCell(rMeta2, idxAmount, firstSheet.getStartTime(), planTimeStyle);

            Row rMeta3 = sheet.createRow(titleRowIdx + 4);
            rMeta3.setHeightInPoints(metaRowHeight);
            setCell(rMeta3, 0, "Склады погрузки:", metaLabelStyle);
            sheet.addMergedRegion(new CellRangeAddress(titleRowIdx + 4, titleRowIdx + 4, 0, 1));
            setCell(rMeta3, 2, sheets.size() > 1 ? "Основной, Розница" : "Основной", metaValueStyle);
            setCell(rMeta3, idxAmount - 2, "Окончание рейса:", planLabelBorderStyle);
            setCell(rMeta3, idxAmount - 1, firstSheet.getEndTime(), planTimeStyle);
            setCell(rMeta3, idxAmount, firstSheet.getEndTime(), planTimeStyle);


            sheet.createRow(titleRowIdx + 5).setHeightInPoints(6);

            int tableStartRow = titleRowIdx + 6;
            int excelHeaderRowNum = tableStartRow + 1;
            sheet.setRepeatingRows(CellRangeAddress.valueOf(excelHeaderRowNum + ":" + excelHeaderRowNum));

            Row headerRow = sheet.createRow(tableStartRow);
            headerRow.setHeightInPoints(tableFontSize * 2.5f);
            for (int i = 0; i < headerList.size(); i++) {
                setCell(headerRow, i, headerList.get(i), headerStyle);
            }

            int wOrder = 5200;
            int wManager = Math.min(5400, Math.max(4200, maxManagerLen * 320 + 600));
            int wAgreement = Math.min(4500, Math.max(3500, maxAgreementLen * 320 + 600));
            int freedWidth = (9600 - wOrder) - (wManager - 4800) - (wAgreement - 3500) + (showNoteCol ? 0 : 2200);

            int wAddr = 10800 + (int) (freedWidth * 0.42);
            int wInfo = 11200 + (int) (freedWidth * 0.38);
            int wRecip = 8600 + (int) (freedWidth * 0.20);
            double fontScale = tableFontSize / 11.0;

            sheet.setColumnWidth(0, 1250);
            sheet.setColumnWidth(1, wAddr);
            sheet.setColumnWidth(2, wInfo);
            sheet.setColumnWidth(3, wRecip);
            sheet.setColumnWidth(idxManager, wManager);
            if (showNoteCol) sheet.setColumnWidth(idxNote, 2200);
            sheet.setColumnWidth(idxOrder, wOrder);
            sheet.setColumnWidth(idxAgreement, wAgreement);
            sheet.setColumnWidth(idxAmount, (int) (6200 * fontScale));
            sheet.setColumnWidth(idxCheck, 1250);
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
                    c0.setCellStyle(pointNumStyle);
                    c1.setCellStyle(cellLeftStyle);

                    String rawInfo = item.getAdditionalInfo() != null ? item.getAdditionalInfo() : "";
                    String rawOrder = stripDocPrefix ? stripDocWords(item.getOrderNumber()) : item.getOrderNumber();
                    String orderText = formatOrdersColumn(rawOrder);
                    String checkBoxesText = buildCheckBoxesForOrder(orderText);

                    String addInfoText = stripDocPrefix ? stripDocWords(rawInfo) : rawInfo;
                    addInfoText = stripDuplicateOrderPrefix(addInfoText, orderText);

                    setHighlightedCell(row, 2, addInfoText, cellLeftStyle, regularTableFont, boldTableFont,
                            "(?iu)(?:оплат[аы]?\\s+по\\s+факту|без\\s+денег|довоз|встретит[^\\n\\r]*)");
                    setCell(row, 3, item.getRecipient(), cellLeftStyle);
                    setCell(row, idxManager, item.getManager(), cellLeftStyle);
                    if (showNoteCol) setCell(row, idxNote, item.getNote(), cellLeftStyle);
                    setHighlightedCell(row, idxOrder, orderText, cellCenterStyle, regularTableFont, boldTableFont,
                            "[А-Яа-яA-Za-z]{1,6}-\\d+");
                    setCell(row, idxAgreement, item.getAgreement(), cellCenterStyle);

                    Cell cAmount = row.createCell(idxAmount);
                    if (item.getAmount() > 0) {
                        cAmount.setCellValue(item.getAmount());
                        calculatedTotalSum += item.getAmount();
                        if (rawInfo.toLowerCase().matches("(?s).*оплат[аы]?\\s+по\\s+факту.*")) {
                            cashOnDeliverySum += item.getAmount();
                        }
                    }
                    cAmount.setCellStyle(amountStyle);
                    setCell(row, idxCheck, checkBoxesText, checkBoxStyle);

                    String shortOrd = orderText.replace("\n", ", ");
                    rowAuditLines.add(String.format(Locale.forLanguageTag("ru-RU"),
                            "Точка №%d (строка Excel %d) | Заказ: %s | Сумма: %,.2f ₽",
                            pointNumber, currentRowIdx + 1, shortOrd.isEmpty() ? "без номера" : shortOrd, item.getAmount()));

                    row.setHeightInPoints(calculateCompactRowHeight(
                            point.getAddress(), items.size(), addInfoText, item.getRecipient(), orderText,
                            wAddr, wInfo, wRecip, wOrder, tableFontSize, density
                    ));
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
                            for (int col = 2; col < idxAmount; col++) {
                                sheet.addMergedRegion(new CellRangeAddress(parentRow, subRow, col, col));
                            }
                            sheet.addMergedRegion(new CellRangeAddress(parentRow, subRow, idxCheck, idxCheck));
                        }
                    }
                }
                pointNumber++;
            }
            if (currentRowIdx > tableStartRow + 1) {
                CellRangeAddress tableBox = new CellRangeAddress(tableStartRow, currentRowIdx - 1, 0, lastColIdx);
                RegionUtil.setBorderTop(BorderStyle.MEDIUM, tableBox, sheet);
                RegionUtil.setBorderBottom(BorderStyle.MEDIUM, tableBox, sheet);
                RegionUtil.setBorderLeft(BorderStyle.MEDIUM, tableBox, sheet);
                RegionUtil.setBorderRight(BorderStyle.MEDIUM, tableBox, sheet);
            }

            String amountColLetter = CellReference.convertNumToColString(idxAmount);
            Row totalRow = sheet.createRow(currentRowIdx);
            totalRow.setHeightInPoints(tableFontSize * 2.2f);

            // Ставим сумму наличных к сдаче прямо рядом слева от слова "Итого:"
            if (cashOnDeliverySum > 0.01) {
                String codFormatted = String.format(Locale.forLanguageTag("ru-RU"), "Налом (по факту): %,.2f ₽   |", cashOnDeliverySum);
                int codStartCol = Math.max(2, idxAmount - 3);
                int codEndCol = idxAmount - 2;
                setCell(totalRow, codStartCol, codFormatted, codInlineStyle);
                if (codEndCol > codStartCol) {
                    sheet.addMergedRegion(new CellRangeAddress(currentRowIdx, currentRowIdx, codStartCol, codEndCol));
                }
            }

            setCell(totalRow, idxAmount - 1, "Итого:", totalLabelStyle);

            Cell totalValCell = totalRow.createCell(idxAmount);
            int firstDataRowExcel = tableStartRow + 2;
            int lastDataRowExcel = currentRowIdx;
            if (lastDataRowExcel >= firstDataRowExcel) {
                totalValCell.setCellFormula("SUM(" + amountColLetter + firstDataRowExcel + ":" + amountColLetter + lastDataRowExcel + ")");
            } else {
                totalValCell.setCellValue(0.0);
            }
            totalValCell.setCellStyle(totalValueStyle);

            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            evaluator.evaluateAll();
            workbook.setForceFormulaRecalculation(true);

            int totalSheetWidth = 0;
            for (int c = 0; c <= lastColIdx; c++) {
                totalSheetWidth += sheet.getColumnWidth(c);
            }
            int fitScale = Math.min(100, Math.max(45, (int) Math.floor(37500.0 * 100.0 / totalSheetWidth)));

            float totalHeightPt = 0f;
            for (int r = 0; r <= currentRowIdx; r++) {
                Row rowObj = sheet.getRow(r);
                if (rowObj != null) totalHeightPt += rowObj.getHeightInPoints();
            }
            float page1CapacityPt = 560f * (100f / fitScale);
            float overflowRatio = (totalHeightPt - page1CapacityPt) / page1CapacityPt;
            boolean slightlyOverOnePage = (overflowRatio > 0.0f && overflowRatio <= 0.14f);

            if (fitToOnePage) {
                sheet.setFitToPage(true);
                sheet.getPrintSetup().setFitWidth((short) 1);
                sheet.getPrintSetup().setFitHeight((short) 1);
            } else {
                sheet.setFitToPage(false);
                sheet.getPrintSetup().setScale((short) fitScale);
            }

            try (FileOutputStream fos = new FileOutputStream(outputFile)) {
                workbook.write(fos);
            }
            return new MergeResult(calculatedTotalSum, cashOnDeliverySum, slightlyOverOnePage, yandexMapUrl, rowAuditLines);
        }
    }
    private String stripDuplicateOrderPrefix(String addInfo, String formattedOrder) {
        if (addInfo == null || addInfo.isEmpty() || formattedOrder == null || formattedOrder.isEmpty()) return addInfo;
        if (!formattedOrder.contains("\n")) {
            String singleOrder = formattedOrder.trim();
            String cleaned = addInfo.replaceFirst("(?iu)^" + Pattern.quote(singleOrder) + "\\s*(?:от\\s+\\d{2}\\.\\d{2}\\.\\d{2,4})?\\s*:?\\s*", "");
            return cleaned.trim();
        }
        return addInfo;
    }

    private String formatOrdersColumn(String text) {
        if (text == null || text.isEmpty()) return "";
        return text.replaceAll(",\\s*(?=[А-Яа-яA-Za-z]{1,6}-\\d+)", "\n").trim();
    }

    private String buildCheckBoxesForOrder(String formattedOrderText) {
        if (formattedOrderText == null || formattedOrderText.isEmpty()) return "☐";
        Matcher m = Pattern.compile("[А-Яа-яA-Za-z]{1,6}-\\d+").matcher(formattedOrderText);
        int count = 0;
        while (m.find()) count++;
        if (count <= 1) return "☐";
        List<String> boxes = new ArrayList<>();
        for (int i = 0; i < count; i++) boxes.add("☐");
        return String.join("\n", boxes);
    }

    private String stripDocWords(String text) {
        if (text == null || text.isEmpty()) return "";
        return text
                .replaceAll("(?iu)реализаци[яиюей]\\s+товаров\\s+и\\s+услуг\\s*:?\\s*", "")
                .replaceAll("(?iu)заказ[ауе]?\\s+клиента\\s*:?\\s*", "")
                .replaceAll("[ \\t]{2,}", " ")
                .replaceAll("(?m)^\\s+", "")
                .trim();
    }

    private void setHighlightedCell(Row row, int col, String text, CellStyle style, Font regularFont, Font boldFont, String regex) {
        Cell cell = row.createCell(col);
        cell.setCellStyle(style);
        if (text == null || text.isEmpty()) {
            cell.setCellValue("");
            return;
        }
        XSSFRichTextString richText = new XSSFRichTextString(text);
        richText.applyFont(regularFont);
        Matcher m = Pattern.compile(regex).matcher(text);
        while (m.find()) {
            richText.applyFont(m.start(), m.end(), boldFont);
        }
        cell.setCellValue(richText);
    }

    private void copyBarcodeFromSource(File sourceFile, Workbook targetWb, Sheet targetSheet, int startRow, int col1, int col2) {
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
                anchor.setCol1(col1);
                anchor.setRow1(startRow);
                anchor.setCol2(col2);
                anchor.setRow2(startRow + 3);
                drawing.createPicture(anchor, picIdx);
            }
        } catch (Exception ignored) {
        }
    }

    private float calculateCompactRowHeight(String address, int totalItemsInPoint,
                                            String addInfoText, String recipientText, String orderText,
                                            int wAddr, int wInfo, int wRecip, int wOrder,
                                            int fontSize, String density) {
        double scale = 11.0 / fontSize;
        int charsAddr = (int) ((wAddr / 348.0) * scale);
        int charsInfo = (int) ((wInfo / 350.0) * scale);
        int charsRecip = (int) ((wRecip / 358.0) * scale);
        int charsOrder = (int) ((wOrder / 355.0) * scale);

        int linesAddInfoTotal = countLines(addInfoText, charsInfo);
        int linesAddInfoPerRow = Math.max(1, (int) Math.ceil((double) linesAddInfoTotal / totalItemsInPoint));
        int linesAddrTotal = countLines(address, charsAddr);
        int linesAddrPerRow = Math.max(1, (int) Math.ceil((double) linesAddrTotal / totalItemsInPoint));
        int linesRecip = countLines(recipientText, charsRecip);
        int linesOrder = countLines(orderText, charsOrder);

        int maxLines = Math.max(1, Math.max(linesAddInfoPerRow, Math.max(linesAddrPerRow, Math.max(linesRecip, linesOrder))));
        float extraAir = "Компактно".equals(density) ? 5.0f : ("Просторно".equals(density) ? 14.0f : 9.5f);
        return maxLines * (fontSize * 1.38f) + extraAir;
    }

    private int countLines(String text, int charsPerLine) {
        if (text == null || text.isEmpty()) return 1;
        int safeChars = Math.max(12, charsPerLine);
        String[] paragraphs = text.split("\\n");
        int totalLines = 0;
        for (String p : paragraphs) {
            totalLines += Math.max(1, (int) Math.ceil((double) p.length() / safeChars));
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

    private CellStyle createStyle(Workbook wb, int fontSize, boolean bold, HorizontalAlignment align,
                                  boolean border, boolean wrap, int indent) {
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
        if (indent > 0 && align == HorizontalAlignment.LEFT) {
            style.setIndention((short) indent);
        }
        if (border) {
            style.setBorderTop(BorderStyle.THIN);
            style.setBorderBottom(BorderStyle.THIN);
            style.setBorderLeft(BorderStyle.THIN);
            style.setBorderRight(BorderStyle.THIN);
        }
        return style;
    }
}
