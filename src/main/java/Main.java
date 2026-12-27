import model.RouteSheet;
import service.ExcelParser;
import service.RouteMergerService;
import service.RouteOptimizer;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.File;
import java.util.*;
import java.util.List;
import java.util.prefs.Preferences;

public class Main {

    private static List<File> selectedFiles = new ArrayList<>();
    private static JTextArea filesPreviewArea;
    private static final Preferences prefs = Preferences.userNodeForPackage(Main.class);

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {}

        SwingUtilities.invokeLater(Main::createAndShowGUI);
    }

    private static void createAndShowGUI() {
        JFrame frame = new JFrame("Авто-сборщик маршрутных листов 1С");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(600, 455);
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

        gbc.gridy = 3;
        JPanel warehousePanel = new JPanel(new BorderLayout(6, 0));
        JLabel lblWarehouse = new JLabel("Склад старта:");
        lblWarehouse.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        JTextField txtWarehouse = new JTextField(prefs.get("warehouseAddress", "Санкт-Петербург, Автомобильная улица, 8"));
        txtWarehouse.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        JButton btnFindMap = new JButton("📍 Проверить / Карта");
        btnFindMap.setFont(new Font("Segoe UI", Font.PLAIN, 11));

        btnFindMap.addActionListener(ev -> {
            String query = txtWarehouse.getText().trim();
            String prettyAddress = RouteOptimizer.resolvePrettyAddress(query);
            if (prettyAddress != null) {
                txtWarehouse.setText(prettyAddress);
                prefs.put("warehouseAddress", prettyAddress);
                JOptionPane.showMessageDialog(frame,
                        "Адрес склада подтверждён и сохранён:\n" + prettyAddress,
                        "Склад найден", JOptionPane.INFORMATION_MESSAGE);
            } else {
                int openWeb = JOptionPane.showConfirmDialog(frame,
                        "Не удалось автоматически распознать адрес.\nОткрыть Яндекс.Карты с этим запросом, чтобы скопировать координаты?",
                        "Открыть карту", JOptionPane.YES_NO_OPTION);
                if (openWeb == JOptionPane.YES_OPTION && Desktop.isDesktopSupported()) {
                    try {
                        String mapQuery = java.net.URLEncoder.encode("Санкт-Петербург " + query, java.nio.charset.StandardCharsets.UTF_8);
                        Desktop.getDesktop().browse(new java.net.URI("https://yandex.ru" + mapQuery));
                    } catch (Exception ignored) {}
                }
            }
        });


        warehousePanel.add(lblWarehouse, BorderLayout.WEST);
        warehousePanel.add(txtWarehouse, BorderLayout.CENTER);
        warehousePanel.add(btnFindMap, BorderLayout.EAST);
        panel.add(warehousePanel, gbc);


        gbc.gridy = 4;
        JCheckBox chkOptimize = new JCheckBox("Умная сортировка точек от склада по карте СПб", true);
        chkOptimize.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        panel.add(chkOptimize, gbc);

        gbc.gridy = 5; gbc.insets = new Insets(10, 6, 6, 6);
        JButton btnProcess = new JButton("Сформировать все маршрутные листы");
        btnProcess.setFont(new Font("Segoe UI", Font.BOLD, 14));
        btnProcess.setPreferredSize(new Dimension(200, 44));
        panel.add(btnProcess, gbc);

        gbc.gridy = 6; gbc.insets = new Insets(4, 6, 0, 6);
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
                statusLabel.setText("Читаю файлы и проверяю комментарии...");
                ExcelParser parser = new ExcelParser();

                Map<String, List<RouteSheet>> driverSheetsMap = new LinkedHashMap<>();
                Map<String, List<File>> driverFilesMap = new LinkedHashMap<>();
                List<RouteSheet> allParsedSheets = new ArrayList<>();

                for (File f : selectedFiles) {
                    RouteSheet rs = parser.parse(f);
                    allParsedSheets.add(rs);
                    String rawDriver = rs.getDriver().trim();
                    String driverKey = rawDriver.isEmpty()
                            ? "Без_водителя_" + f.getName()
                            : rawDriver.toLowerCase().replaceAll("\\s+", " ");

                    driverSheetsMap.computeIfAbsent(driverKey, k -> new ArrayList<>()).add(rs);
                    driverFilesMap.computeIfAbsent(driverKey, k -> new ArrayList<>()).add(f);
                }

                boolean prioritizeDeadlines = false;
                List<String> deadlineNotes = RouteOptimizer.findDeadlineNotes(allParsedSheets);
                if (!deadlineNotes.isEmpty()) {
                    StringBuilder askMsg = new StringBuilder("В комментариях найдены точки с ограничением по времени:\n\n");
                    for (String note : deadlineNotes) {
                        askMsg.append(note).append("\n");
                    }
                    askMsg.append("\nУчитывать эти комментарии и поставить их в начало маршрута?");

                    int answer = JOptionPane.showConfirmDialog(
                            frame,
                            askMsg.toString(),
                            "Проверка комментариев",
                            JOptionPane.YES_NO_OPTION,
                            JOptionPane.QUESTION_MESSAGE
                    );
                    prioritizeDeadlines = (answer == JOptionPane.YES_OPTION);
                }

                String warehouseAddress = txtWarehouse.getText().trim();
                prefs.put("warehouseAddress", warehouseAddress);

                String savedPath = prefs.get("lastSaveDir", "");
                File defaultDir = (!savedPath.isEmpty() && new File(savedPath).exists())
                        ? new File(savedPath)
                        : selectedFiles.get(0).getParentFile();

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
                prefs.put("lastSaveDir", targetDir.getAbsolutePath());

                RouteMergerService merger = new RouteMergerService();
                List<File> createdFiles = new ArrayList<>();
                StringBuilder summaryReport = new StringBuilder("Сформированы маршрутные листы:\n\n");
                boolean hasMismatch = false;
                boolean optimizeRoute = chkOptimize.isSelected();

                for (Map.Entry<String, List<RouteSheet>> entry : driverSheetsMap.entrySet()) {
                    String key = entry.getKey();
                    List<RouteSheet> sheets = entry.getValue();
                    List<File> files = driverFilesMap.get(key);

                    List<Integer> indices = new ArrayList<>();
                    for (int i = 0; i < sheets.size(); i++) indices.add(i);
                    indices.sort(Comparator.comparing(idx -> extractRouteNumber(sheets.get(idx).getTitle())));

                    List<RouteSheet> sortedSheets = new ArrayList<>();
                    List<File> sortedFiles = new ArrayList<>();
                    double expectedTotal = 0.0;
                    for (int idx : indices) {
                        RouteSheet s = sheets.get(idx);
                        sortedSheets.add(s);
                        sortedFiles.add(files.get(idx));
                        expectedTotal += s.getOriginalTotal();
                    }

                    String safeFileName = merger.buildOutputFileName(sortedSheets);
                    File outputFile = new File(targetDir, safeFileName);

                    if (outputFile.exists()) {
                        String baseName = outputFile.getName().replaceFirst("(?i)\\.xlsx$", "");
                        int counter = 2;
                        while (outputFile.exists()) {
                            outputFile = new File(targetDir, baseName + " (" + counter + ").xlsx");
                            counter++;
                        }
                    }

                    double actualTotal = merger.mergeAndSave(
                            sortedSheets, sortedFiles, outputFile, optimizeRoute, prioritizeDeadlines, warehouseAddress
                    );
                    createdFiles.add(outputFile);

                    String checkStatus;
                    if (expectedTotal > 0 && Math.abs(expectedTotal - actualTotal) > 0.02) {
                        hasMismatch = true;
                        checkStatus = String.format(" [⚠️ РАСХОЖДЕНИЕ: в 1С %.2f, у нас %.2f]", expectedTotal, actualTotal);
                    } else {
                        checkStatus = String.format(" [✅ Сумма сошлась: %.2f ₽]", actualTotal);
                    }
                    summaryReport.append("• ").append(outputFile.getName()).append(checkStatus).append("\n");
                }

                statusLabel.setText(hasMismatch ? "Внимание: проверьте расхождение сумм!" : "Готово! Все суммы сошлись с 1С");
                int msgType = hasMismatch ? JOptionPane.WARNING_MESSAGE : JOptionPane.INFORMATION_MESSAGE;

                if (createdFiles.size() == 1) {
                    int openChoice = JOptionPane.showConfirmDialog(frame,
                            summaryReport + "\nОткрыть готовый файл прямо сейчас?",
                            hasMismatch ? "Внимание" : "Успех", JOptionPane.YES_NO_OPTION, msgType);
                    if (openChoice == JOptionPane.YES_OPTION && Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(createdFiles.get(0));
                    }
                } else {
                    int openFolderChoice = JOptionPane.showConfirmDialog(frame,
                            summaryReport + "\nОткрыть папку с готовыми файлами?",
                            "Готово (" + createdFiles.size() + " шт.)", JOptionPane.YES_NO_OPTION, msgType);
                    if (openFolderChoice == JOptionPane.YES_OPTION && Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(targetDir);
                    }
                }
            } catch (Throwable ex) {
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

    private static int extractRouteNumber(String title) {
        if (title == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("№\\s*[А-Яа-яA-Za-z-]*?(\\d+)").matcher(title);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
}
