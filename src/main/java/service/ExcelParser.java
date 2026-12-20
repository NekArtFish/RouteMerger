package service;

import model.DeliveryItem;
import model.RoutePoint;
import model.RouteSheet;
import org.apache.poi.ss.usermodel.*;

import java.io.File;
import java.io.FileInputStream;
import java.util.HashMap;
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

            // 1. Читаем шапку документа и ищем строку заголовков таблицы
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

            // 2. Читаем строки таблицы до строки "Итого"
            for (int r = headerRowIndex + 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;

                String rowWholeText = getRowText(row);
                if (rowWholeText.contains("Итого:")) {
                    break;
                }

                String numText = getCellText(row, colNum);
                String address = getCellText(row, colAddress);
                String addInfo = getCellText(row, colAddInfo);
                String recipient = getCellText(row, colRecipient);
                String manager = getCellText(row, colManager);
                String note = getCellText(row, colNote);
                String orderNumber = getCellText(row, colOrder);
                String agreement = getCellText(row, colAgreement);

                // Собираем суммы из колонки "Сумма" и соседних объединённых ячеек справа (игнорируя #NULL!)
                String amountRaw = collectAmountText(row, colAmount);

                // Новая точка начинается, если в колонке № стоит цифра или сменился непустой адрес
                boolean isNewNumber = numText.matches("\\d+");
                if (isNewNumber || (!address.isEmpty() && currentPoint == null)) {
                    currentPoint = new RoutePoint(address);
                    routeSheet.addPoint(currentPoint);
                } else if (!address.isEmpty() && currentPoint != null
                        && !normalizeAddress(address).equals(normalizeAddress(currentPoint.getAddress()))) {
                    currentPoint = new RoutePoint(address);
                    routeSheet.addPoint(currentPoint);
                }

                boolean hasData = !orderNumber.isEmpty() || !amountRaw.isEmpty()
                        || !addInfo.isEmpty() || !note.isEmpty() || !recipient.isEmpty();

                if (currentPoint != null && hasData) {
                    String[] amountParts = amountRaw.isEmpty() ? new String[0] : amountRaw.split("[\\n\\r]+");
                    if (amountParts.length > 1) {
                        for (int idx = 0; idx < amountParts.length; idx++) {
                            double singleVal = sumAllNumbersInText(amountParts[idx]);
                            if (idx == 0) {
                                currentPoint.addItem(new DeliveryItem(
                                        addInfo, recipient, manager, note, orderNumber, agreement, singleVal
                                ));
                            } else {
                                currentPoint.addItem(new DeliveryItem(
                                        "", "", "", "", "", "", singleVal
                                ));
                            }
                        }
                    } else {
                        double totalRowAmount = sumAllNumbersInText(amountRaw);
                        currentPoint.addItem(new DeliveryItem(
                                addInfo, recipient, manager, note, orderNumber, agreement, totalRowAmount
                        ));
                    }
                }
            }

            return routeSheet;
        }
    }

    private String normalizeAddress(String addr) {
        if (addr == null) return "";
        return addr.toLowerCase().replaceAll("\\s+", " ").trim();
    }

    private String collectAmountText(Row row, int colAmount) {
        if (colAmount < 0) return "";
        java.util.List<String> amounts = new java.util.ArrayList<>();
        Pattern numPattern = Pattern.compile("\\b\\d{1,3}(?:[\\s\\u00A0]\\d{3})+(?:[.,]\\d+)?\\b|\\b\\d+(?:[.,]\\d+)?\\b");

        for (int c = colAmount; c < row.getLastCellNum(); c++) {
            String val = getCellText(row, c);
            if (!val.isEmpty()) {
                Matcher m = numPattern.matcher(val);
                while (m.find()) {
                    amounts.add(m.group().trim());
                }
            }
        }
        return String.join("\n", amounts);
    }


    private double sumAllNumbersInText(String text) {
        if (text == null || text.isEmpty()) return 0.0;
        double sum = 0.0;
        for (String line : text.split("[\\n\\r]+")) {
            String cleaned = line.replaceAll("[\\s\\u00A0]", "").replace(",", ".");
            try {
                sum += Double.parseDouble(cleaned);
            } catch (NumberFormatException ignored) {
            }
        }
        return sum;
    }

    private String formatMultiAmounts(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] lines = raw.split("[\\n\\r]+");
        if (lines.length <= 1) return "";
        java.text.DecimalFormatSymbols symbols = new java.text.DecimalFormatSymbols(new java.util.Locale("ru", "RU"));
        symbols.setGroupingSeparator(' ');
        symbols.setDecimalSeparator(',');
        java.text.DecimalFormat df = new java.text.DecimalFormat("#,##0.00", symbols);

        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String cleaned = line.replaceAll("[\\s\\u00A0]", "").replace(",", ".");
            try {
                double val = Double.parseDouble(cleaned);
                if (sb.length() > 0) sb.append("\n");
                sb.append(df.format(val));
            } catch (NumberFormatException ignored) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(line);
            }
        }
        return sb.toString();
    }

    // Главный фильтр: отсекаем любые ошибки формул 1С (#NULL!, #ЗНАЧ!, #REF! и т.д.)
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
            if (entry.getKey().startsWith(prefix)) {
                return entry.getValue();
            }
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