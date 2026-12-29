import model.RouteSheet;
import service.ExcelParser;
import service.RouteMergerService;
import service.RouteOptimizer;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.dnd.*;
import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.prefs.Preferences;

public class Main {

    private static List<File> selectedFiles = new ArrayList<>();
    private static JTextArea filesPreviewArea;
    private static JLabel statusLabel;
    private static JLabel lblWarehouseStatus;
    private static JProgressBar progressBar;
    private static JButton btnProcess;
    private static JButton btnSelectFiles;
    private static JButton btnOpenFolder;
    private static JButton btnTodayMaps;
    private static final Preferences prefs = Preferences.userNodeForPackage(Main.class);

    private static class DriverOutcome {
        final String driverName;
        final File outputFile;
        final double expectedSum;
        final double actualSum;
        final double cashSum;
        final String mapUrl;
        final List<String> rowAuditLines;

        DriverOutcome(String driverName, File outputFile, double expectedSum, double actualSum,
                      double cashSum, String mapUrl, List<String> rowAuditLines) {
            this.driverName = driverName;
            this.outputFile = outputFile;
            this.expectedSum = expectedSum;
            this.actualSum = actualSum;
            this.cashSum = cashSum;
            this.mapUrl = mapUrl;
            this.rowAuditLines = rowAuditLines;
        }

        boolean isMismatch() {
            return expectedSum > 0 && Math.abs(expectedSum - actualSum) > 0.02;
        }
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {}

        SwingUtilities.invokeLater(Main::createAndShowGUI);
    }

    private static void createAndShowGUI() {
        JFrame frame = new JFrame("Авто-сборщик маршрутных листов 1С");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(790, 620);
        frame.setLocationRelativeTo(null);
        frame.setResizable(false);

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(5, 5, 5, 5);

        JLabel titleLabel = new JLabel("Пакетная обработка и объединение маршрутов по водителям");
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 14));
        gbc.gridx = 0; gbc.gridy = 0; gbc.gridwidth = 2;
        panel.add(titleLabel, gbc);

        gbc.gridy = 1;
        btnSelectFiles = new JButton("Выбрать файлы маршрутов (или перетащи мышкой в окно ниже)");
        btnSelectFiles.setFont(new Font("Segoe UI", Font.BOLD, 13));
        btnSelectFiles.setPreferredSize(new Dimension(200, 38));
        panel.add(btnSelectFiles, gbc);

        gbc.gridy = 2;
        filesPreviewArea = new JTextArea(6, 40);
        filesPreviewArea.setEditable(false);
        filesPreviewArea.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        filesPreviewArea.setText("Файлы пока не выбраны.\nНажми кнопку выше или перетащи файлы .xlsx из папки прямо сюда.");
        filesPreviewArea.setBackground(new Color(248, 249, 250));
        enableDragAndDrop(filesPreviewArea);
        JScrollPane filesScroll = new JScrollPane(filesPreviewArea);
        filesScroll.setPreferredSize(new Dimension(720, 115));
        panel.add(filesScroll, gbc);

        panel.add(new JScrollPane(filesPreviewArea), gbc);

        gbc.gridy = 3;
        JPanel warehousePanel = new JPanel(new BorderLayout(6, 0));
        JLabel lblWarehouse = new JLabel("Склад старта:");
        lblWarehouse.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        JTextField txtWarehouse = new JTextField(prefs.get("warehouseAddress", "Санкт-Петербург, Автомобильная улица, 8"));
        txtWarehouse.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        JPanel whRightPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        lblWarehouseStatus = new JLabel();
        lblWarehouseStatus.setFont(new Font("Segoe UI", Font.BOLD, 11));
        updateWarehouseBadge(txtWarehouse.getText());

        JButton btnFindMap = new JButton("📍 Проверить");
        btnFindMap.setFont(new Font("Segoe UI", Font.PLAIN, 11));

        whRightPanel.add(lblWarehouseStatus);
        whRightPanel.add(btnFindMap);

        txtWarehouse.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { updateWarehouseBadge(txtWarehouse.getText()); }
            @Override public void removeUpdate(DocumentEvent e) { updateWarehouseBadge(txtWarehouse.getText()); }
            @Override public void changedUpdate(DocumentEvent e) { updateWarehouseBadge(txtWarehouse.getText()); }
        });

        btnFindMap.addActionListener(ev -> {
            String query = txtWarehouse.getText().trim();
            setBusyState(frame, true, "Ищу координаты склада на карте...");
            new SwingWorker<String, Void>() {
                @Override
                protected String doInBackground() {
                    return RouteOptimizer.resolvePrettyAddress(query);
                }

                @Override
                protected void done() {
                    setBusyState(frame, false, "Готов к работе");
                    try {
                        String prettyAddress = get();
                        if (prettyAddress != null) {
                            txtWarehouse.setText(prettyAddress);
                            prefs.put("warehouseAddress", prettyAddress);
                            updateWarehouseBadge(prettyAddress);
                            JOptionPane.showMessageDialog(frame,
                                    "Адрес склада подтверждён и сохранён:\n" + prettyAddress,
                                    "Склад найден", JOptionPane.INFORMATION_MESSAGE);
                        } else {
                            updateWarehouseBadge(query);
                            int openWeb = JOptionPane.showConfirmDialog(frame,
                                    "Не удалось автоматически распознать адрес.\nОткрыть Яндекс.Карты с этим запросом, чтобы скопировать координаты?",
                                    "Открыть карту", JOptionPane.YES_NO_OPTION);
                            if (openWeb == JOptionPane.YES_OPTION && Desktop.isDesktopSupported()) {
                                String mapQuery = URLEncoder.encode("Санкт-Петербург " + query, StandardCharsets.UTF_8);
                                String mapUrl = "https://" + "yandex.ru/maps/2/saint-petersburg/?text=" + mapQuery;
                                Desktop.getDesktop().browse(new URI(mapUrl));
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }.execute();
        });

        warehousePanel.add(lblWarehouse, BorderLayout.WEST);
        warehousePanel.add(txtWarehouse, BorderLayout.CENTER);
        warehousePanel.add(whRightPanel, BorderLayout.EAST);
        panel.add(warehousePanel, gbc);

        gbc.gridy = 4;
        JPanel stylePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JLabel lblHeaderFont = new JLabel("Шрифт шапки:");
        lblHeaderFont.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        Integer[] headerSizes = {10, 11, 12, 13, 14, 15, 16};
        JComboBox<Integer> cmbHeaderFont = new JComboBox<>(headerSizes);
        cmbHeaderFont.setSelectedItem(prefs.getInt("headerFontSize", 11));

        JLabel lblTableFont = new JLabel("Шрифт таблицы:");
        lblTableFont.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        Integer[] tableSizes = {10, 11, 12, 13, 14};
        JComboBox<Integer> cmbTableFont = new JComboBox<>(tableSizes);
        cmbTableFont.setSelectedItem(prefs.getInt("tableFontSize", 12));

        JLabel lblDensity = new JLabel("Отступы:");
        lblDensity.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        String[] densities = {"Компактно", "Стандарт", "Просторно"};
        JComboBox<String> cmbDensity = new JComboBox<>(densities);
        cmbDensity.setSelectedItem(prefs.get("tableDensity", "Стандарт"));

        stylePanel.add(lblHeaderFont);
        stylePanel.add(cmbHeaderFont);
        stylePanel.add(lblTableFont);
        stylePanel.add(cmbTableFont);
        stylePanel.add(lblDensity);
        stylePanel.add(cmbDensity);
        panel.add(stylePanel, gbc);

        gbc.gridy = 5;
        JCheckBox chkOptimize = new JCheckBox("Умная сортировка точек от склада по карте СПб и ЛО",
                prefs.getBoolean("optimizeRoute", true));
        chkOptimize.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        panel.add(chkOptimize, gbc);

        gbc.gridy = 6;
        JCheckBox chkStripDocWords = new JCheckBox("Убрать слова «Реализация товаров и услуг» (оставить только номера ЦБ-...)",
                prefs.getBoolean("stripDocWords", true));
        chkStripDocWords.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        panel.add(chkStripDocWords, gbc);

        gbc.gridy = 7;
        JCheckBox chkDirectPrint = new JCheckBox("🖨️ Сразу отправить на принтер после сохранения", false);
        chkDirectPrint.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        panel.add(chkDirectPrint, gbc);

        gbc.gridy = 8; gbc.insets = new Insets(10, 5, 5, 5);
        JPanel actionPanel = new JPanel(new BorderLayout(8, 0));
        btnProcess = new JButton("Сформировать маршруты");
        btnProcess.setFont(new Font("Segoe UI", Font.BOLD, 13));
        btnProcess.setPreferredSize(new Dimension(250, 44));

        JPanel rightActions = new JPanel(new GridLayout(1, 2, 8, 0));
        btnTodayMaps = new JButton("Карты за сегодня");
        btnTodayMaps.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnTodayMaps.setPreferredSize(new Dimension(175, 44));

        btnOpenFolder = new JButton("Сохранённые маршруты");
        btnOpenFolder.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnOpenFolder.setPreferredSize(new Dimension(210, 44));


        rightActions.add(btnTodayMaps);
        rightActions.add(btnOpenFolder);
        actionPanel.add(btnProcess, BorderLayout.CENTER);
        actionPanel.add(rightActions, BorderLayout.EAST);
        panel.add(actionPanel, gbc);

        gbc.gridy = 9; gbc.insets = new Insets(4, 5, 2, 5);
        progressBar = new JProgressBar();
        progressBar.setPreferredSize(new Dimension(200, 14));
        progressBar.setVisible(false);
        panel.add(progressBar, gbc);

        gbc.gridy = 10; gbc.insets = new Insets(2, 5, 0, 5);
        statusLabel = new JLabel("Готов к работе", SwingConstants.CENTER);
        statusLabel.setFont(new Font("Segoe UI", Font.ITALIC, 12));
        panel.add(statusLabel, gbc);

        btnSelectFiles.addActionListener(e -> {
            File[] files = chooseMultipleExcelFiles(frame);
            if (files != null && files.length > 0) updateSelectedFiles(Arrays.asList(files));
        });

        btnTodayMaps.addActionListener(e -> showTodayMapsDialog(frame));

        btnOpenFolder.addActionListener(e -> {
            String savedPath = prefs.get("lastSaveDir", "");
            File dir = (!savedPath.isEmpty() && new File(savedPath).exists())
                    ? new File(savedPath) : new File(System.getProperty("user.home"), "Downloads");
            if (dir.exists() && Desktop.isDesktopSupported()) {
                try { Desktop.getDesktop().open(dir); } catch (Exception ignored) {}
            }
        });

        btnProcess.addActionListener(e -> {
            if (selectedFiles.isEmpty()) {
                JOptionPane.showMessageDialog(frame, "Сначала выбери хотя бы один файл маршрутного листа!",
                        "Внимание", JOptionPane.WARNING_MESSAGE);
                return;
            }
            try {
                statusLabel.setText("Читаю файлы и проверяю дубликаты...");
                ExcelParser parser = new ExcelParser();
                Map<String, List<RouteSheet>> driverSheetsMap = new LinkedHashMap<>();
                Map<String, List<File>> driverFilesMap = new LinkedHashMap<>();
                List<RouteSheet> allParsedSheets = new ArrayList<>();
                Set<String> seenRouteTitles = new HashSet<>();
                List<String> skippedDuplicates = new ArrayList<>();

                for (File f : selectedFiles) {
                    RouteSheet rs = parser.parse(f);
                    String titleKey = rs.getTitle().trim().toLowerCase();
                    if (!titleKey.isEmpty() && !seenRouteTitles.add(titleKey)) {
                        skippedDuplicates.add(f.getName() + " (" + rs.getTitle().trim() + ")");
                        continue;
                    }
                    allParsedSheets.add(rs);
                    String rawDriver = rs.getDriver().trim();
                    String driverKey = rawDriver.isEmpty() ? "Без_водителя_" + f.getName()
                            : rawDriver.toLowerCase().replaceAll("\\s+", " ");
                    driverSheetsMap.computeIfAbsent(driverKey, k -> new ArrayList<>()).add(rs);
                    driverFilesMap.computeIfAbsent(driverKey, k -> new ArrayList<>()).add(f);
                }

                if (!skippedDuplicates.isEmpty()) {
                    JOptionPane.showMessageDialog(frame,
                            "Пропущены дублирующиеся файлы:\n• " + String.join("\n• ", skippedDuplicates),
                            "Защита от дублей", JOptionPane.INFORMATION_MESSAGE);
                }

                boolean prioritizeDeadlines = false;
                List<String> deadlineNotes = RouteOptimizer.findDeadlineNotes(allParsedSheets);
                if (!deadlineNotes.isEmpty()) {
                    StringBuilder askMsg = new StringBuilder("В комментариях найдены точки с ограничением по времени:\n\n");
                    for (String note : deadlineNotes) askMsg.append(note).append("\n");
                    askMsg.append("\nУчитывать эти комментарии и поставить их в начало маршрута?");
                    int answer = JOptionPane.showConfirmDialog(frame, askMsg.toString(),
                            "Проверка комментариев", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
                    prioritizeDeadlines = (answer == JOptionPane.YES_OPTION);
                }

                String warehouseAddress = txtWarehouse.getText().trim();
                int selectedHeaderFont = (Integer) cmbHeaderFont.getSelectedItem();
                int selectedTableFont = (Integer) cmbTableFont.getSelectedItem();
                String selectedDensity = (String) cmbDensity.getSelectedItem();
                boolean optimizeRoute = chkOptimize.isSelected();
                boolean stripDocWords = chkStripDocWords.isSelected();
                boolean directPrint = chkDirectPrint.isSelected();

                prefs.put("warehouseAddress", warehouseAddress);
                prefs.putInt("headerFontSize", selectedHeaderFont);
                prefs.putInt("tableFontSize", selectedTableFont);
                prefs.put("tableDensity", selectedDensity);
                prefs.putBoolean("optimizeRoute", optimizeRoute);
                prefs.putBoolean("stripDocWords", stripDocWords);

                String savedPath = prefs.get("lastSaveDir", "");
                File defaultDir = (!savedPath.isEmpty() && new File(savedPath).exists())
                        ? new File(savedPath) : selectedFiles.get(0).getParentFile();

                JFileChooser dirChooser = new JFileChooser(defaultDir);
                dirChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                dirChooser.setDialogTitle("Выберите папку для сохранения готовых маршрутных листов");
                dirChooser.setSelectedFile(defaultDir);

                if (dirChooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
                    statusLabel.setText("Сохранение отменено");
                    return;
                }

                File targetDir = dirChooser.getSelectedFile();
                if (!targetDir.exists()) targetDir.mkdirs();
                prefs.put("lastSaveDir", targetDir.getAbsolutePath());

                final boolean finalPrioritize = prioritizeDeadlines;
                setBusyState(frame, true, optimizeRoute
                        ? "Ищу координаты точек на карте СПб и ЛО..."
                        : "Формирую маршрутные листы Excel...");

                new SwingWorker<List<DriverOutcome>, String>() {
                    @Override
                    protected List<DriverOutcome> doInBackground() throws Exception {
                        RouteMergerService merger = new RouteMergerService();
                        List<DriverOutcome> outcomes = new ArrayList<>();
                        int current = 0;
                        int totalDrivers = driverSheetsMap.size();

                        for (Map.Entry<String, List<RouteSheet>> entry : driverSheetsMap.entrySet()) {
                            current++;
                            String key = entry.getKey();
                            List<RouteSheet> sheets = entry.getValue();
                            List<File> files = driverFilesMap.get(key);
                            String driverName = sheets.get(0).getDriver().isEmpty() ? "Без водителя" : sheets.get(0).getDriver();

                            publish("Обрабатываю (" + current + "/" + totalDrivers + "): " + driverName + "...");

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

                            RouteMergerService.MergeResult res = merger.mergeAndSave(
                                    sortedSheets, sortedFiles, outputFile, optimizeRoute, finalPrioritize,
                                    warehouseAddress, selectedHeaderFont, selectedTableFont, selectedDensity,
                                    true, stripDocWords, false
                            );

                            if (res.slightlyOverOnePage) {
                                int fitChoice = JOptionPane.showConfirmDialog(frame,
                                        "Файл «" + outputFile.getName() + "» вылезает на 2-й лист всего на 1–2 строки.\nУместить его целиком на 1 лист А4?",
                                        "Оптимизация печати", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
                                if (fitChoice == JOptionPane.YES_OPTION) {
                                    res = merger.mergeAndSave(
                                            sortedSheets, sortedFiles, outputFile, optimizeRoute, finalPrioritize,
                                            warehouseAddress, selectedHeaderFont, selectedTableFont, selectedDensity,
                                            true, stripDocWords, true
                                    );
                                }
                            }

                            publish("Сверяю суммы с 1С (" + current + "/" + totalDrivers + "): " + driverName + "...");
                            Thread.sleep(250);

                            if (res.yandexMapUrl != null) {
                                saveTodayMapRecord(driverName, outputFile.getName(), res.yandexMapUrl);
                            }

                            if (directPrint && Desktop.isDesktopSupported()) {
                                try { Desktop.getDesktop().print(outputFile); } catch (Exception ignored) {}
                            }

                            outcomes.add(new DriverOutcome(
                                    driverName, outputFile, expectedTotal, res.totalSum,
                                    res.cashOnDeliverySum, res.yandexMapUrl, res.rowAuditLines
                            ));
                        }
                        return outcomes;
                    }

                    @Override
                    protected void process(List<String> chunks) {
                        if (!chunks.isEmpty()) statusLabel.setText(chunks.get(chunks.size() - 1));
                    }

                    @Override
                    protected void done() {
                        try {
                            List<DriverOutcome> outcomes = get();
                            updateWarehouseBadge(txtWarehouse.getText());
                            boolean anyMismatch = outcomes.stream().anyMatch(DriverOutcome::isMismatch);
                            setBusyState(frame, false, anyMismatch
                                    ? "⚠️ Внимание: есть расхождение сумм с 1С!"
                                    : "✅ Готово! Сверка сумм пройдена на 100%");
                            showAuditResultDialog(frame, outcomes, targetDir);
                        } catch (Exception ex) {
                            setBusyState(frame, false, "Ошибка при обработке!");
                            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                            JOptionPane.showMessageDialog(frame, "Произошла ошибка:\n" + cause.getMessage(), "Ошибка", JOptionPane.ERROR_MESSAGE);
                        }
                    }
                }.execute();
            } catch (Throwable ex) {
                setBusyState(frame, false, "Ошибка при обработке!");
                JOptionPane.showMessageDialog(frame, "Произошла ошибка:\n" + ex.getMessage(), "Ошибка", JOptionPane.ERROR_MESSAGE);
            }
        });

        frame.add(panel);
        frame.setVisible(true);
    }

    private static void updateWarehouseBadge(String address) {
        if (lblWarehouseStatus == null) return;
        if (RouteOptimizer.isWarehouseConfirmed(address)) {
            lblWarehouseStatus.setText("✔ Подтверждён");
            lblWarehouseStatus.setForeground(new Color(46, 125, 50));
        } else {
            lblWarehouseStatus.setText("! Не проверен");
            lblWarehouseStatus.setForeground(new Color(216, 67, 21));
        }
    }

    private static void saveTodayMapRecord(String driver, String fileName, String url) {
        try {
            File file = new File("today_maps.txt");
            String todayStr = LocalDate.now().toString();
            List<String> lines = new ArrayList<>();
            if (file.exists()) {
                List<String> oldLines = java.nio.file.Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
                if (!oldLines.isEmpty() && todayStr.equals(oldLines.get(0).trim())) {
                    for (int i = 1; i < oldLines.size(); i++) lines.add(oldLines.get(i));
                }
            }
            String timeStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
            lines.add(0, timeStr + " | " + driver + " (" + fileName + ")||" + url);

            List<String> toWrite = new ArrayList<>();
            toWrite.add(todayStr);
            toWrite.addAll(lines);
            java.nio.file.Files.write(file.toPath(), toWrite, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private static void showTodayMapsDialog(JFrame parent) {
        String todayStr = LocalDate.now().toString();
        List<String> records = new ArrayList<>();
        try {
            File file = new File("today_maps.txt");
            if (file.exists()) {
                List<String> all = java.nio.file.Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
                if (!all.isEmpty() && todayStr.equals(all.get(0).trim())) {
                    for (int i = 1; i < all.size(); i++) records.add(all.get(i));
                }
            }
        } catch (Exception ignored) {
        }

        if (records.isEmpty()) {
            JOptionPane.showMessageDialog(parent,
                    "Сегодня (" + LocalDate.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) + ") маршруты ещё не формировались.",
                    "Карты за сегодня", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        JDialog dlg = new JDialog(parent, "Маршруты в Яндекс.Картах за сегодня (" +
                LocalDate.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) + ")", true);
        dlg.setSize(760, 460);
        dlg.setLocationRelativeTo(parent);
        dlg.setLayout(new BorderLayout(8, 8));

        JPanel listPanel = new JPanel();
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        for (String line : records) {
            String[] parts = line.split("\\|\\|");
            if (parts.length != 2) continue;
            String labelText = parts[0];
            String mapUrl = parts[1];

            JPanel row = new JPanel(new BorderLayout(10, 8));
            row.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(180, 195, 210), 1),
                    BorderFactory.createEmptyBorder(12, 14, 12, 14)
            ));
            row.setBackground(Color.WHITE);

            JLabel lbl = new JLabel("<html><span style='font-size:13pt'><b>" + labelText + "</b></span></html>");
            row.add(lbl, BorderLayout.NORTH);

            JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
            btns.setOpaque(false);
            JButton btnOpen = styleBigButton("Открыть карту", new Color(227, 242, 253), new Color(13, 71, 161));
            btnOpen.addActionListener(ev -> {
                try { Desktop.getDesktop().browse(new URI(mapUrl)); } catch (Exception ignored) {}
            });

            JButton btnCopy = styleBigButton("Скопировать ссылку водителю", new Color(255, 248, 225), new Color(230, 81, 0));
            btnCopy.addActionListener(ev -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(mapUrl), null);
                btnCopy.setText("✔ Ссылка скопирована!");
            });

            btns.add(btnOpen);
            btns.add(btnCopy);
            row.add(btns, BorderLayout.SOUTH);

            listPanel.add(row);
            listPanel.add(Box.createVerticalStrut(10));
        }

        dlg.add(new JScrollPane(listPanel), BorderLayout.CENTER);
        JButton btnClose = styleBigButton("Закрыть", new Color(238, 238, 238), Color.BLACK);
        btnClose.addActionListener(ev -> dlg.dispose());
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 10));
        bottom.add(btnClose);
        dlg.add(bottom, BorderLayout.SOUTH);
        dlg.setVisible(true);
    }



    private static void showAuditResultDialog(JFrame parent, List<DriverOutcome> outcomes, File targetDir) {
        boolean anyMismatch = outcomes.stream().anyMatch(DriverOutcome::isMismatch);
        JDialog dialog = new JDialog(parent, "Результат обработки и сверка сумм с 1С", true);
        dialog.setSize(820, anyMismatch ? 580 : 470);
        dialog.setLocationRelativeTo(parent);
        dialog.setLayout(new BorderLayout(10, 10));

        JPanel banner = new JPanel(new BorderLayout(8, 6));
        banner.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        banner.setBackground(anyMismatch ? new Color(198, 40, 40) : new Color(46, 125, 50));

        JLabel lblBannerTitle = new JLabel(anyMismatch
                ? "! ВНИМАНИЕ: ОБНАРУЖЕНО РАСХОЖДЕНИЕ СУММ С 1С"
                : "✔ СВЕРКА СУММ ПРОЙДЕНА УСПЕШНО (100% СОВПАДЕНИЕ С 1С)", SwingConstants.CENTER);
        lblBannerTitle.setFont(new Font("Segoe UI", Font.BOLD, 17));
        lblBannerTitle.setForeground(Color.WHITE);

        double grandTotal = outcomes.stream().mapToDouble(o -> o.actualSum).sum();
        JLabel lblBannerSub = new JLabel(String.format(Locale.forLanguageTag("ru-RU"),
                "Общая сумма по сформированным маршрутам: %,.2f ₽", grandTotal), SwingConstants.CENTER);
        lblBannerSub.setFont(new Font("Segoe UI", Font.BOLD, 14));
        lblBannerSub.setForeground(Color.WHITE);

        banner.add(lblBannerTitle, BorderLayout.NORTH);
        banner.add(lblBannerSub, BorderLayout.SOUTH);
        dialog.add(banner, BorderLayout.NORTH);

        JPanel centerPanel = new JPanel();
        centerPanel.setLayout(new BoxLayout(centerPanel, BoxLayout.Y_AXIS));
        centerPanel.setBorder(BorderFactory.createEmptyBorder(10, 16, 10, 16));

        for (DriverOutcome o : outcomes) {
            JPanel card = new JPanel(new BorderLayout(10, 10));
            card.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(o.isMismatch() ? new Color(211, 47, 47) : new Color(129, 199, 132), 2),
                    BorderFactory.createEmptyBorder(14, 16, 14, 16)
            ));
            card.setBackground(o.isMismatch() ? new Color(255, 235, 238) : new Color(241, 248, 233));

            String statusText = o.isMismatch()
                    ? String.format(Locale.forLanguageTag("ru-RU"),
                    "<html><div style='font-size:14pt; line-height:1.4'><b>%s</b> — %s<br>" +
                            "<font color='#B71C1C'><b>РАСХОЖДЕНИЕ: в 1С %,.2f ₽, в файле %,.2f ₽ (разница %+,.2f ₽)</b></font></div></html>",
                    o.driverName, o.outputFile.getName(), o.expectedSum, o.actualSum, o.actualSum - o.expectedSum)
                    : String.format(Locale.forLanguageTag("ru-RU"),
                    "<html><div style='font-size:14pt; line-height:1.4'><b>%s</b> — %s<br>" +
                            "<font color='#1B5E20'><b>Сумма сошлась: %,.2f ₽</b></font>%s</div></html>",
                    o.driverName, o.outputFile.getName(), o.actualSum,
                    o.cashSum > 0.01 ? String.format(Locale.forLanguageTag("ru-RU"), " &nbsp;|&nbsp; <b>Налом: %,.2f ₽</b>", o.cashSum) : "");

            JLabel lblCardInfo = new JLabel(statusText);
            card.add(lblCardInfo, BorderLayout.NORTH);

            JPanel cardBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
            cardBtns.setOpaque(false);

            if (o.mapUrl != null) {
                JButton btnMap = styleBigButton("Открыть карту", new Color(227, 242, 253), new Color(13, 71, 161));
                btnMap.addActionListener(ev -> {
                    try { Desktop.getDesktop().browse(new URI(o.mapUrl)); } catch (Exception ignored) {}
                });

                JButton btnCopyLink = styleBigButton("Скопировать ссылку водителю", new Color(255, 248, 225), new Color(230, 81, 0));
                btnCopyLink.addActionListener(ev -> {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(o.mapUrl), null);
                    btnCopyLink.setText("✔ Ссылка скопирована!");
                });
                cardBtns.add(btnMap);
                cardBtns.add(btnCopyLink);
            }

            JButton btnOpenFile = o.isMismatch()
                    ? styleBigButton("Поправить вручную", new Color(255, 205, 210), new Color(183, 28, 28))
                    : styleBigButton("Открыть Excel", new Color(200, 230, 201), new Color(27, 94, 32));
            btnOpenFile.addActionListener(ev -> {
                try { Desktop.getDesktop().open(o.outputFile); } catch (Exception ignored) {}
            });
            cardBtns.add(btnOpenFile);

            card.add(cardBtns, BorderLayout.CENTER);

            if (o.isMismatch() && !o.rowAuditLines.isEmpty()) {
                JTextArea auditArea = new JTextArea(6, 50);
                auditArea.setEditable(false);
                auditArea.setFont(new Font("Consolas", Font.PLAIN, 12));
                auditArea.setText("Детализация строк файла для ручной проверки расхождения:\n" + String.join("\n", o.rowAuditLines));
                card.add(new JScrollPane(auditArea), BorderLayout.SOUTH);
            }

            centerPanel.add(card);
            centerPanel.add(Box.createVerticalStrut(10));
        }

        dialog.add(new JScrollPane(centerPanel), BorderLayout.CENTER);

        JPanel bottomPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 10));
        JButton btnFolder = styleBigButton("Сохранённые маршруты", new Color(232, 234, 246), new Color(26, 35, 126));
        btnFolder.addActionListener(ev -> {
            try { Desktop.getDesktop().open(targetDir); } catch (Exception ignored) {}
        });

        JButton btnClose = styleBigButton("Закрыть", new Color(238, 238, 238), Color.BLACK);
        btnClose.addActionListener(ev -> dialog.dispose());

        bottomPanel.add(btnFolder);
        bottomPanel.add(btnClose);
        dialog.add(bottomPanel, BorderLayout.SOUTH);
        dialog.setVisible(true);
    }

    private static JButton styleBigButton(String text, Color bg, Color fg) {
        JButton btn = new JButton(text);
        btn.setFont(new Font("Segoe UI", Font.BOLD, 13));
        btn.setBackground(bg);
        btn.setForeground(fg);
        btn.setFocusPainted(false);
        btn.setPreferredSize(new Dimension(Math.max(150, text.length() * 10 + 36), 38));
        return btn;
    }


    private static void setBusyState(JFrame frame, boolean busy, String text) {
        statusLabel.setText(text);
        progressBar.setIndeterminate(busy);
        progressBar.setVisible(busy);
        btnProcess.setEnabled(!busy);
        btnSelectFiles.setEnabled(!busy);
        btnOpenFolder.setEnabled(!busy);
        btnTodayMaps.setEnabled(!busy);
        frame.setCursor(busy ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) : Cursor.getDefaultCursor());
    }

    private static void updateSelectedFiles(List<File> files) {
        selectedFiles = new ArrayList<>(files);
        selectedFiles.sort(Comparator.comparing(File::getName));
        StringBuilder sb = new StringBuilder("Выбрано файлов: " + selectedFiles.size() + "\n");
        for (int i = 0; i < selectedFiles.size(); i++) {
            sb.append(i + 1).append(". ").append(selectedFiles.get(i).getName()).append("\n");
        }
        filesPreviewArea.setText(sb.toString());
        statusLabel.setText("Нажми «Сформировать маршрутные листы»");
    }

    private static void enableDragAndDrop(JComponent component) {
        new DropTarget(component, new DropTargetAdapter() {
            @Override
            @SuppressWarnings("unchecked")
            public void drop(DropTargetDropEvent dtde) {
                try {
                    dtde.acceptDrop(DnDConstants.ACTION_COPY);
                    List<File> dropped = (List<File>) dtde.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    List<File> excelFiles = new ArrayList<>();
                    for (File f : dropped) {
                        String low = f.getName().toLowerCase();
                        if (low.endsWith(".xlsx") || low.endsWith(".xls")) excelFiles.add(f);
                    }
                    if (!excelFiles.isEmpty()) updateSelectedFiles(excelFiles);
                } catch (Exception ignored) {}
            }
        });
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
