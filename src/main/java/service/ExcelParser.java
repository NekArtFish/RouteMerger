package service;

import model.DeliveryItem;
import model.RoutePoint;
import model.RouteSheet;
import org.apache.poi.ss.usermodel.*;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ExcelParser {

    private final DataFormatter formatter = new DataFormatter();

    public RouteSheet parse(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file);
             Workbook workbook = WorkbookFactory.create(fis)) {

            Sheet sheet = workbook.getSheetAt(0);

            String title = "";
            String transport = "";
            String driver = "";
            String startTime = "";
            String endTime = "";

            int headerRowIndex = -1;
            Map<String, Integer> colMap = new HashMap<>();

            for (int r = 0; r <= Math.min(25, sheet.getLastRowNum()); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;

                for (int c = 0; c < row.getLastCellNum(); c++) {
                    String text = getCellText(row, c);
                    if (text.isEmpty()) continue;

                    if (text.contains("Маршрутный лист")) {
                        title = text;
                    } else if (text.startsWith("Транспорт")) {
                        transport = findRightValue(row, c);
                    } else if (text.startsWith("Водитель")) {
                        driver = findRightValue(row, c);
                    } else if (text.startsWith("Начало рейса")) {
                        startTime = findRightValue(row, c);
                    } else if (text.startsWith("Окончание рейса")) {
                        endTime = findRightValue(row, c);
                    }

                    if (text.equals("Адрес") || text.equals("Распоряжения") || text.equals("Сумма")) {
                        headerRowIndex = r;
                    }
                }

                if (headerRowIndex == r) {
                    for (int c = 0; c < row.getLastCellNum(); c++) {
                        String colName = getCellText(row, c).replace("\n", " ").trim();
                        if (!colName.isEmpty()) {
                            colMap.put(colName, c);
                        }
                    }
                    break;
                }
            }

            if (headerRowIndex == -1) {
                throw new IllegalStateException("Не найдена таблица маршрута в файле: " + file.getName());
            }

            RouteSheet routeSheet = new RouteSheet(title, transport, driver);

            int colNum = findColumn(colMap, "№");
            int colAddress = findColumn(colMap, "Адрес");
            int colAddInfo = findColumn(colMap, "Дополнительная");
            int colRecipient = findColumn(colMap, "Получатель");
            int colManager = findColumn(colMap, "Менеджер");
            int colNote = findColumn(colMap, "Прим");
            int colOrder = findColumn(colMap, "Распоряжен");
            int colAgreement = findColumn(colMap, "Согл");
            int colAmount = findColumn(colMap, "Сумма");
            routeSheet.setStartTime(startTime);
            routeSheet.setEndTime(endTime);

            RoutePoint currentPoint = null;
            double rawFileSum = 0.0;

            for (int r = headerRowIndex + 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;

                String rowWholeText = getRowText(row);
                if (rowWholeText.contains("Итого:")) {
                    break;
                }

                String numText = getCellText(row, colNum);
                String address = getCellText(row, colAddress);
                String orderNumber = getCellText(row, colOrder);
                String addInfo = cleanAddInfo(getCellText(row, colAddInfo), orderNumber);
                String recipient = getCellText(row, colRecipient);
                String manager = getCellText(row, colManager);
                String note = getCellText(row, colNote);
                String agreement = getCellText(row, colAgreement);

                List<Double> amounts = collectNumericAmounts(row, colAmount);
                for (Double val : amounts) {
                    rawFileSum += val;
                }

                boolean isNewNumber = numText.matches("\\d+");
                if (isNewNumber || (!address.isEmpty() && currentPoint == null)) {
                    currentPoint = new RoutePoint(address);
                    routeSheet.addPoint(currentPoint);
                } else if (!address.isEmpty() && currentPoint != null
                        && !normalizeAddress(address).equals(normalizeAddress(currentPoint.getAddress()))) {
                    currentPoint = new RoutePoint(address);
                    routeSheet.addPoint(currentPoint);
                }
                boolean hasData = !orderNumber.isEmpty() || !amounts.isEmpty()
                        || !addInfo.isEmpty() || !note.isEmpty() || !recipient.isEmpty();

                if (currentPoint != null && hasData) {
                    if (amounts.size() > 1) {
                        for (int idx = 0; idx < amounts.size(); idx++) {
                            if (idx == 0) {
                                currentPoint.addItem(new DeliveryItem(
                                        addInfo, recipient, manager, note, orderNumber, agreement, amounts.get(idx)
                                ));
                            } else {
                                DeliveryItem subItem = new DeliveryItem(
                                        "", "", "", "", "", "", amounts.get(idx)
                                );
                                subItem.setDisplayAmount("MERGED_SUB");
                                currentPoint.addItem(subItem);
                            }
                        }
                    } else {
                        double singleVal = amounts.isEmpty() ? 0.0 : amounts.get(0);
                        currentPoint.addItem(new DeliveryItem(
                                addInfo, recipient, manager, note, orderNumber, agreement, singleVal
                        ));
                    }
                }
            }

            routeSheet.setOriginalTotal(rawFileSum);
            return routeSheet;
        }
    }

    private String cleanAddInfo(String addInfo, String orderNumber) {
        if (addInfo == null || addInfo.isEmpty()) return "";
        String[] lines = addInfo.split("[\\n\\r]+");
        if (orderNumber == null || orderNumber.isEmpty()) return addInfo.trim();

        Matcher m = Pattern.compile("[А-Яа-яA-Za-z]{1,6}-\\d+").matcher(orderNumber);
        List<String> orderCodes = new ArrayList<>();
        while (m.find()) orderCodes.add(m.group());
        if (orderCodes.isEmpty()) return addInfo.trim();

        boolean hasAnyOrderTag = false;
        for (String line : lines) {
            if (Pattern.compile("[А-Яа-яA-Za-z]{1,6}-\\d+").matcher(line).find()) {
                hasAnyOrderTag = true;
                break;
            }
        }
        if (!hasAnyOrderTag) return addInfo.trim();

        StringBuilder filtered = new StringBuilder();
        boolean keepCurrentBlock = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (Pattern.compile("[А-Яа-яA-Za-z]{1,6}-\\d+").matcher(trimmed).find()) {
                keepCurrentBlock = false;
                for (String code : orderCodes) {
                    if (trimmed.contains(code)) {
                        keepCurrentBlock = true;
                        break;
                    }
                }
            }
            if (keepCurrentBlock) {
                if (filtered.length() > 0) filtered.append("\n");
                filtered.append(trimmed);
            }
        }
        return filtered.length() > 0 ? filtered.toString() : addInfo.trim();
    }

    private String normalizeAddress(String addr) {
        if (addr == null) return "";
        return addr.toLowerCase().replaceAll("\\s+", " ").trim();
    }

    private List<Double> collectNumericAmounts(Row row, int colAmount) {
        List<Double> result = new ArrayList<>();
        if (colAmount < 0 || row == null) return result;

        for (int c = colAmount; c < row.getLastCellNum(); c++) {
            Cell cell = row.getCell(c);
            if (cell == null) continue;

            if (cell.getCellType() == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
                double num = cell.getNumericCellValue();
                if (num != 0.0) result.add(num);
                continue;
            }
            if (cell.getCellType() == CellType.FORMULA && cell.getCachedFormulaResultType() == CellType.NUMERIC) {
                double num = cell.getNumericCellValue();
                if (num != 0.0) result.add(num);
                continue;
            }

            String val = getCellText(row, c);
            if (!val.isEmpty()) {
                for (String line : val.split("[\\n\\r]+")) {
                    parseTokensInLine(line.trim(), result);
                }
            }
        }
        return result;
    }

    private void parseTokensInLine(String line, List<Double> out) {
        if (line.isEmpty()) return;
        String[] tokens = line.split("[\\s\\u00A0]+");
        StringBuilder currentNum = new StringBuilder();
        int spaceGroups = 0;
        boolean hasDecimal = false;

        for (String tok : tokens) {
            if (!tok.matches("\\d+(?:[.,]\\d{1,2})?")) {
                flushNumber(currentNum, out);
                spaceGroups = 0;
                hasDecimal = false;
                continue;
            }

            boolean tokHasDecimal = tok.contains(",") || tok.contains(".");
            String intPart = tokHasDecimal ? tok.split("[.,]")[0] : tok;

            if (currentNum.length() == 0) {
                currentNum.append(tok);
                hasDecimal = tokHasDecimal;
            } else if (!hasDecimal && intPart.length() == 3 && spaceGroups < 2) {
                // Проверяем: если уже есть 1 пробел (например "45 695") и следом идёт "531" (> 15 млн),
                // то это не 45 миллионов, а два отдельных числа ("45 695" и "531 ...")!
                if (spaceGroups == 1) {
                    double testVal = Double.parseDouble(currentNum.toString().replace(",", ".") + intPart);
                    if (testVal > 15_000_000.0) {
                        flushNumber(currentNum, out);
                        currentNum.append(tok);
                        spaceGroups = 0;
                        hasDecimal = tokHasDecimal;
                        continue;
                    }
                }
                currentNum.append(tok);
                spaceGroups++;
                if (tokHasDecimal) hasDecimal = true;
            } else {
                flushNumber(currentNum, out);
                currentNum.append(tok);
                spaceGroups = 0;
                hasDecimal = tokHasDecimal;
            }
        }
        flushNumber(currentNum, out);
    }

    private void flushNumber(StringBuilder sb, List<Double> out) {
        if (sb.length() == 0) return;
        try {
            double val = Double.parseDouble(sb.toString().replace(",", "."));
            if (val != 0.0) out.add(val);
        } catch (NumberFormatException ignored) {
        }
        sb.setLength(0);
    }



    private String getCellText(Row row, int colIndex) {
        if (colIndex < 0 || row == null) return "";
        Cell cell = row.getCell(colIndex);
        if (cell == null) return "";
        if (cell.getCellType() == CellType.ERROR) return "";
        String text = formatter.formatCellValue(cell).trim();
        if (text.startsWith("#")) return "";
        return text;
    }

    private String findRightValue(Row row, int startCol) {
        for (int c = startCol + 1; c < row.getLastCellNum(); c++) {
            String val = getCellText(row, c);
            if (!val.isEmpty()) return val;
        }
        return "";
    }

    private int findColumn(Map<String, Integer> colMap, String prefix) {
        for (Map.Entry<String, Integer> entry : colMap.entrySet()) {
            if (entry.getKey().startsWith(prefix)) return entry.getValue();
        }
        return -1;
    }

    private String getRowText(Row row) {
        StringBuilder sb = new StringBuilder();
        for (int c = 0; c < row.getLastCellNum(); c++) {
            sb.append(getCellText(row, c)).append(" ");
        }
        return sb.toString();
    }
}
