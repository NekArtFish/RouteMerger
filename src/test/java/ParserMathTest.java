import model.RouteSheet;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import service.ExcelParser;
import service.RouteMergerService;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

public class ParserMathTest {

    public static void main(String[] args) throws Exception {
        File f1 = createMockSheet("test_998.xlsx", "Маршрутный лист № ЦБ-998 от 28 декабря 2026 г.",
                new String[]{"1 748 984,4\n298 884,2", "45 695 531 669,4", "1 079 330,6"});
        File f2 = createMockSheet("test_1001.xlsx", "Маршрутный лист № ЦБ-1001 от 28 декабря 2026 г.",
                new String[]{"1 748 984,4 298 884,2", "45 695 531 669,4", "1 079 330,6"}
        );

        ExcelParser parser = new ExcelParser();
        RouteSheet s1 = parser.parse(f1);
        RouteSheet s2 = parser.parse(f2);

        double expected = (1748984.4 + 298884.2 + 45695.0 + 531669.4 + 1079330.6) * 2;

        File out = new File("test_merged_result.xlsx");

        RouteMergerService merger = new RouteMergerService();
        double actual = merger.mergeAndSave(
                List.of(s1, s2), List.of(f1, f2), out, false, false, "", 11, 12, "Стандарт", false, true, false
        ).totalSum;




        System.out.printf("Ожидаемая сумма: %.2f%n", expected);
        System.out.printf("Фактическая сумма: %.2f%n", actual);

        if (Math.abs(expected - actual) > 0.001) {
            throw new AssertionError("ОШИБКА МАТЕМАТИКИ! Разница: " + (actual - expected));
        }

        f1.delete();
        f2.delete();
        out.delete();
        System.out.println("✅ ВСЕ 5 СЛОЖНЫХ СЛУЧАЕВ ПРОЙДЕНЫ БЕЗ ЕДИНОЙ КОПЕЙКИ ОШИБКИ!");
    }

    private static File createMockSheet(String name, String title, String[] sums) throws Exception {
        File file = new File(name);
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Лист1");
            s.createRow(1).createCell(0).setCellValue(title);
            Row r3 = s.createRow(3); r3.createCell(0).setCellValue("Транспорт:"); r3.createCell(2).setCellValue("ЛАРГУС");
            Row r4 = s.createRow(4); r4.createCell(0).setCellValue("Водитель:"); r4.createCell(2).setCellValue("Тестов Тест");
            Row h = s.createRow(6);
            String[] cols = {"№", "Адрес", "Дополнительная информация", "Получатель", "Менеджер", "Прим", "Распоряжения", "Согл-ие", "Сумма"};
            for (int i = 0; i < cols.length; i++) h.createCell(i).setCellValue(cols[i]);

            for (int i = 0; i < sums.length; i++) {
                Row r = s.createRow(7 + i);
                r.createCell(0).setCellValue(i + 1);
                r.createCell(1).setCellValue("г. Санкт-Петербург, ул. Тестовая, д. " + (i + 1));
                r.createCell(6).setCellValue("ЦБ-" + (100 + i));
                r.createCell(8).setCellValue(sums[i]);
            }
            try (FileOutputStream fos = new FileOutputStream(file)) {
                wb.write(fos);
            }
        }
        return file;
    }
}
