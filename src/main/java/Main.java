import model.RouteSheet;
import service.ExcelParser;
import service.RouteMergerService;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.File;
import java.util.*;
import java.util.List;

public class Main {

    private static List<File> selectedFiles = new ArrayList<>();
    private static JTextArea filesPreviewArea;

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {}

        SwingUtilities.invokeLater(Main::createAndShowGUI);
    }

    private static void createAndShowGUI() {
        JFrame frame = new JFrame("Авто-сборщик маршрутных листов 1С");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(560, 380);
        frame.setLocationRelativeTo(null);
        frame.setResizable(false);

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(15, 20, 15, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(6, 6, 6, 6);

        JLabel titleLabel = new JLabel("Пакетная обработка и объединение маршрутов по водителям");
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 14));
        gbc.gridx = 0; gbc.gridy = 0; gbc.gridwidth = 2;
        panel.add(titleLabel, gbc);

        gbc.gridy = 1;
        JButton btnSelectFiles = new JButton("Выбрать файлы маршрутов (1 или все сразу за день)");
        btnSelectFiles.setFont(new Font("Segoe UI", Font.BOLD, 13));
        btnSelectFiles.setPreferredSize(new Dimension(200, 38));
        panel.add(btnSelectFiles, gbc);

        gbc.gridy = 2;
        filesPreviewArea = new JTextArea(7, 40);
        filesPreviewArea.setEditable(false);
        filesPreviewArea.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        filesPreviewArea.setText("Файлы пока не выбраны.\nНажми кнопку выше и выдели 1 файл или сразу всю пачку выгрузок из 1С.");
        filesPreviewArea.setBackground(new Color(248, 249, 250));
        JScrollPane scrollPane = new JScrollPane(filesPreviewArea);
        panel.add(scrollPane, gbc);

        gbc.gridy = 3; gbc.insets = new Insets(12, 6, 6, 6);
        JButton btnProcess = new JButton("Сформировать все маршрутные листы");
        btnProcess.setFont(new Font("Segoe UI", Font.BOLD, 14));
        btnProcess.setPreferredSize(new Dimension(200, 44));
        panel.add(btnProcess, gbc);

        gbc.gridy = 4; gbc.insets = new Insets(4, 6, 0, 6);
        JLabel statusLabel = new JLabel("Готов к работе", SwingConstants.CENTER);
        statusLabel.setFont(new Font("Segoe UI", Font.ITALIC, 12));
        panel.add(statusLabel, gbc);

        btnSelectFiles.addActionListener(e -> {
            File[] files = chooseMultipleExcelFiles(frame);
            if (files != null && files.length > 0) {
                selectedFiles = new ArrayList<>(Arrays.asList(files));
                selectedFiles.sort(Comparator.comparing(File::getName));
                StringBuilder sb = new StringBuilder("Выбрано файлов: " + selectedFiles.size() + "\n");
                for (int i = 0; i < selectedFiles.size(); i++) {
                    sb.append(i + 1).append(". ").append(selectedFiles.get(i).getName()).append("\n");
                }
                filesPreviewArea.setText(sb.toString());
                statusLabel.setText("Нажми «Сформировать», чтобы сгруппировать по водителям");
            }
        });

        btnProcess.addActionListener(e -> {
            if (selectedFiles.isEmpty()) {
                JOptionPane.showMessageDialog(frame,
                        "Сначала выбери хотя бы один файл маршрутного листа!",
                        "Внимание", JOptionPane.WARNING_MESSAGE);
                return;
            }

            try {
                statusLabel.setText("Читаю файлы и распределяю по водителям...");
                ExcelParser parser = new ExcelParser();

                // Группируем файлы и распарсенные листы по нормализованной фамилии водителя
                Map<String, List<RouteSheet>> driverSheetsMap = new LinkedHashMap<>();
                Map<String, List<File>> driverFilesMap = new LinkedHashMap<>();

                for (File f : selectedFiles) {
                    RouteSheet rs = parser.parse(f);
                    String rawDriver = rs.getDriver().trim();
                    String driverKey = rawDriver.isEmpty()
                            ? "Без_водителя_" + f.getName()
                            : rawDriver.toLowerCase().replaceAll("\\s+", " ");

                    driverSheetsMap.computeIfAbsent(driverKey, k -> new ArrayList<>()).add(rs);
                    driverFilesMap.computeIfAbsent(driverKey, k -> new ArrayList<>()).add(f);
                }

                // Спрашиваем папку, куда сохранить все готовые файлы (по умолчанию — папка первого файла)
                File defaultDir = selectedFiles.get(0).getParentFile();
                JFileChooser dirChooser = new JFileChooser(defaultDir);
                dirChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                dirChooser.setDialogTitle("Выберите папку для сохранения готовых маршрутных листов");
                dirChooser.setSelectedFile(defaultDir);

                if (dirChooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
                    statusLabel.setText("Сохранение отменено");
                    return;
                }

                File targetDir = dirChooser.getSelectedFile();
                if (!targetDir.exists()) {
                    targetDir.mkdirs();
                }

                RouteMergerService merger = new RouteMergerService();
                List<File> createdFiles = new ArrayList<>();
                StringBuilder summaryReport = new StringBuilder("Сформированы маршрутные листы:\n\n");

                for (Map.Entry<String, List<RouteSheet>> entry : driverSheetsMap.entrySet()) {
                    String key = entry.getKey();
                    List<RouteSheet> sheets = entry.getValue();
                    List<File> files = driverFilesMap.get(key);

                    // Сортируем маршруты одного водителя по номеру (например ЦБ-943 перед ЦБ-945)
                    List<Integer> indices = new ArrayList<>();
                    for (int i = 0; i < sheets.size(); i++) indices.add(i);
                    indices.sort(Comparator.comparing(idx -> extractRouteNumber(sheets.get(idx).getTitle())));

                    List<RouteSheet> sortedSheets = new ArrayList<>();
                    List<File> sortedFiles = new ArrayList<>();
                    List<String> routeNumbers = new ArrayList<>();
                    for (int idx : indices) {
                        sortedSheets.add(sheets.get(idx));
                        sortedFiles.add(files.get(idx));
                        String num = extractRouteNumber(sheets.get(idx).getTitle());
                        if (!num.isEmpty()) routeNumbers.add(num);
                    }

                    RouteSheet first = sortedSheets.get(0);
                    String driverDisplayName = first.getDriver().trim().isEmpty() ? "Водитель" : first.getDriver().trim();
                    String routeDate = extractRouteDate(first.getTitle());
                    String datePart = routeDate.isEmpty() ? "" : " " + routeDate;
                    String numbersPart = routeNumbers.isEmpty() ? "" : " (" + String.join(", ", routeNumbers) + ")";

                    String rawFileName = (sortedSheets.size() > 1)
                            ? driverDisplayName + " Сводный" + numbersPart + datePart + ".xlsx"
                            : driverDisplayName + numbersPart + datePart + ".xlsx";

                    String safeFileName = rawFileName.replaceAll("[\\\\/:*?\"<>|]", "_");
                    File outputFile = new File(targetDir, safeFileName);

                    if (outputFile.exists()) {
                        String baseName = outputFile.getName().replaceFirst("(?i)\\.xlsx$", "");
                        int counter = 2;
                        while (outputFile.exists()) {
                            outputFile = new File(targetDir, baseName + " (" + counter + ").xlsx");
                            counter++;
                        }
                    }

                    merger.mergeAndSave(sortedSheets, sortedFiles, outputFile);
                    createdFiles.add(outputFile);
                    summaryReport.append("• ").append(outputFile.getName()).append("\n");
                }

                statusLabel.setText("Готово! Создано файлов: " + createdFiles.size());

                if (createdFiles.size() == 1) {
                    int openChoice = JOptionPane.showConfirmDialog(frame,
                            summaryReport + "\nОткрыть готовый файл прямо сейчас?",
                            "Успех", JOptionPane.YES_NO_OPTION);
                    if (openChoice == JOptionPane.YES_OPTION && Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(createdFiles.get(0));
                    }
                } else {
                    int openFolderChoice = JOptionPane.showConfirmDialog(frame,
                            summaryReport + "\nОткрыть папку с готовыми файлами?",
                            "Готово (" + createdFiles.size() + " шт.)", JOptionPane.YES_NO_OPTION);
                    if (openFolderChoice == JOptionPane.YES_OPTION && Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(targetDir);
                    }
                }
            } catch (Exception ex) {
                statusLabel.setText("Ошибка при обработке!");
                JOptionPane.showMessageDialog(frame,
                        "Произошла ошибка:\n" + ex.getMessage(),
                        "Ошибка", JOptionPane.ERROR_MESSAGE);
                ex.printStackTrace();
            }
        });

        frame.add(panel);
        frame.setVisible(true);
    }

    private static File[] chooseMultipleExcelFiles(Component parent) {
        File downloadsDir = new File(System.getProperty("user.home"), "Downloads");
        JFileChooser chooser = downloadsDir.exists() ? new JFileChooser(downloadsDir) : new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setDialogTitle("Выделите 1 или все файлы маршрутов из 1С (Ctrl+A или мышкой)");
        chooser.setFileFilter(new FileNameExtensionFilter("Excel файлы (*.xls, *.xlsx)", "xls", "xlsx"));
        return chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFiles() : null;
    }

    private static String extractRouteNumber(String title) {
        if (title == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("№\\s*([А-Яа-яA-Za-z0-9-]+)").matcher(title);
        return m.find() ? m.group(1) : "";
    }

    private static String extractRouteDate(String title) {
        if (title == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("от\\s+(\\d{1,2})\\s+([а-яА-Я]+)\\s+(\\d{4})").matcher(title);
        if (m.find()) {
            String day = String.format("%02d", Integer.parseInt(m.group(1)));
            String monthWord = m.group(2).toLowerCase();
            String yearShort = m.group(3).substring(2);
            String month = switch (monthWord) {
                case "января" -> "01";
                case "февраля" -> "02";
                case "марта" -> "03";
                case "апреля" -> "04";
                case "мая" -> "05";
                case "июня" -> "06";
                case "июля" -> "07";
                case "августа" -> "08";
                case "сентября" -> "09";
                case "октября" -> "10";
                case "ноября" -> "11";
                case "декабря" -> "12";
                default -> "00";
            };
            return day + "." + month + "." + yearShort;
        }
        return "";
    }
}
