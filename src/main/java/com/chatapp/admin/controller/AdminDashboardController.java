package com.chatapp.admin.controller;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.text.NumberFormat;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import com.chatapp.admin.component.ChartPane;
import com.chatapp.admin.component.MetricCard;
import com.chatapp.admin.dto.AdminProfile;
import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.service.StatisticsService;
import com.chatapp.admin.service.StatisticsService.MonthlyMetric;
import javafx.application.Platform;
import com.chatapp.admin.navigation.AdminRoute;

import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

public class AdminDashboardController {

    private static final ZoneOffset VIETNAM = ZoneOffset.ofHours(7);
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final DateTimeFormatter ROW_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm");
    private final XYChart.Series<String, Number> registrations = new XYChart.Series<>();
    private final XYChart.Series<String, Number> activity = new XYChart.Series<>();
    private StatisticsService service;
    private long summarySequence;
    private long registrationSequence;
    private long activitySequence;

    @FXML
    private Label heroGreetingLabel;

    @FXML
    private Label heroDateLabel;

    @FXML
    private MetricCard totalUsersCard;

    @FXML
    private MetricCard activeUsersCard;

    @FXML
    private MetricCard groupsCard;

    @FXML
    private MetricCard pendingReportsCard;

    @FXML
    private ChartPane registrationChartPane;

    @FXML
    private ChartPane activityChartPane;

    @FXML
    private VBox recentUsersList;

    @FXML
    private VBox newUsersList;

    @FXML
    private Label dashboardStatus;

    private Consumer<AdminRoute> navigationHandler = route -> {
    };

    private String adminDisplayName = "Admin";

    @FXML
    private void initialize() {
        configureHero();
        configureRegistrationChart();
        configureActivityChart();
        int year = LocalDate.now(VIETNAM).getYear();
        registrationChartPane.configureYear(year, value -> loadChart(MonthlyMetric.REGISTRATION, value));
        activityChartPane.configureYear(year, value -> loadChart(MonthlyMetric.ACTIVITY, value));
        renderMetrics(null);
        showListMessage(recentUsersList, "Chưa tải dữ liệu.");
        showListMessage(newUsersList, "Chưa tải dữ liệu.");
    }

    public void setAdminProfile(AdminProfile profile) {
        adminDisplayName = profile.displayName();
        configureHero();
    }

    public void setNavigationHandler(
        Consumer<AdminRoute> navigationHandler
    ) {
        this.navigationHandler = navigationHandler != null
            ? navigationHandler
            : route -> {
            };
    }

    @FXML
    private void showAllUsers() {
        navigationHandler.accept(AdminRoute.USERS);
    }

    @FXML
    private void showAllNewUsers() {
        navigationHandler.accept(AdminRoute.NEW_USERS);
    }

    private void configureHero() {
        int hour = LocalTime.now(VIETNAM).getHour();
        String greeting;

        if (hour < 12) {
            greeting = "Chào buổi sáng";
        } else if (hour < 18) {
            greeting = "Chào buổi chiều";
        } else {
            greeting = "Chào buổi tối";
        }

        heroGreetingLabel.setText(
            greeting + ", " + adminDisplayName + "!"
        );

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(
            "d 'tháng' M, uuuu",
            Locale.forLanguageTag("vi-VN")
        );
        heroDateLabel.setText(LocalDate.now(VIETNAM).format(formatter));
    }

    public void load(StatisticsService service) {
        this.service = service;
        refresh();
    }

    @FXML
    private void refresh() {
        if (service == null) return;
        loadSummary();
        registrationChartPane.reloadYear();
        activityChartPane.reloadYear();
    }

    private void loadSummary() {
        long sequence = ++summarySequence;
        dashboardStatus.setText("Đang tải tổng quan…");
        renderMetrics(null);
        showListMessage(recentUsersList, "Đang tải…");
        showListMessage(newUsersList, "Đang tải…");
        service.dashboard().whenComplete((summary, error) -> Platform.runLater(() -> {
            if (sequence != summarySequence || dashboardStatus.getScene() == null) return;
            if (error != null) {
                dashboardStatus.setText("Không thể tải tổng quan. Bấm Làm mới để thử lại.");
                showListMessage(recentUsersList, "Tải thất bại.");
                showListMessage(newUsersList, "Tải thất bại.");
                return;
            }
            dashboardStatus.setText("");
            renderMetrics(summary);
            populateUserList(recentUsersList, summary.recentUsers().stream()
                .map(row -> dashboardUser(row.user(), row.activityAt())).toList());
            populateUserList(newUsersList, summary.newAccounts().stream()
                .map(row -> dashboardUser(row, row.getCreatedAt())).toList());
        }));
    }

    private void renderMetrics(StatisticsService.DashboardSummary summary) {
        if (summary == null) {
            totalUsersCard.setMetric("Tổng người dùng", "—", "", "fas-users", false);
            activeUsersCard.setMetric("Hoạt động tháng này", "—", "", "fas-chart-line", false);
            groupsCard.setMetric("Nhóm chat", "—", "", "fas-comments", false);
            pendingReportsCard.setMetric("Báo cáo chờ xử lý", "—", "", "fas-shield-alt", true);
            return;
        }
        totalUsersCard.setMetric("Tổng người dùng", number(summary.totalUsers()),
            number(summary.newUsers()) + " đăng ký tháng này", "fas-users", false);
        activeUsersCard.setMetric("Hoạt động tháng này", number(summary.activeUsers()),
            "Số người đã mở ứng dụng", "fas-chart-line", false);
        groupsCard.setMetric("Nhóm chat", number(summary.groups()),
            number(summary.newGroups()) + " nhóm mới tháng này", "fas-comments", false);
        pendingReportsCard.setMetric("Báo cáo chờ xử lý", number(summary.pendingReports()),
            summary.pendingReports() > 0 ? "Cần xem xét" : "Đã xử lý hết", "fas-shield-alt", true);
    }

    private void configureRegistrationChart() {
        CategoryAxis xAxis = createMonthAxis();
        NumberAxis yAxis = new NumberAxis();
        configureNumberAxis(yAxis);

        BarChart<String, Number> chart = new BarChart<>(
            xAxis,
            yAxis
        );
        chart.getStyleClass().addAll(
            "dashboard-chart",
            "registration-chart"
        );
        chart.setLegendVisible(false);
        chart.setAnimated(false);
        chart.setBarGap(4);
        chart.setCategoryGap(22);
        chart.setHorizontalGridLinesVisible(true);
        chart.setVerticalGridLinesVisible(false);

        chart.getData().add(registrations);
        registrationChartPane.setHeader("Người dùng đăng ký mới", "Số tài khoản mới theo từng tháng", "BIỂU ĐỒ CỘT");
        registrationChartPane.setChart(chart);
    }

    private void configureActivityChart() {
        CategoryAxis xAxis = createMonthAxis();
        NumberAxis yAxis = new NumberAxis();
        configureNumberAxis(yAxis);

        LineChart<String, Number> chart = new LineChart<>(
            xAxis,
            yAxis
        );
        chart.getStyleClass().addAll(
            "dashboard-chart",
            "activity-chart"
        );
        chart.setLegendVisible(false);
        chart.setCreateSymbols(true);
        chart.setAnimated(false);
        chart.setHorizontalGridLinesVisible(true);
        chart.setVerticalGridLinesVisible(false);

        chart.getData().add(activity);
        activityChartPane.setHeader("Người dùng hoạt động", "Người có mở ứng dụng theo từng tháng", "BIỂU ĐỒ ĐƯỜNG");
        activityChartPane.setChart(chart);
    }

    private void loadChart(MonthlyMetric metric, String rawYear) {
        if (service == null) return;
        boolean registration = metric == MonthlyMetric.REGISTRATION;
        long sequence = registration ? ++registrationSequence : ++activitySequence;
        ChartPane pane = registration ? registrationChartPane : activityChartPane;
        var series = registration ? registrations : activity;
        series.getData().clear();
        pane.setStats();
        int year;
        try {
            year = Integer.parseInt(rawYear.strip());
            if (year < 1 || year > 9999) throw new NumberFormatException();
        } catch (NumberFormatException error) {
            pane.setInsight("", "Nhập năm từ 1 đến 9999.", true);
            return;
        }
        pane.setInsight("", "Đang tải năm " + year + "…", false);
        service.monthly(year, metric).whenComplete((values, error) -> Platform.runLater(() -> {
            if (sequence != (registration ? registrationSequence : activitySequence) || pane.getScene() == null) return;
            if (error != null) {
                pane.setInsight("", "Không thể tải năm " + year + ". Bấm Xem để thử lại.", true);
                return;
            }
            for (int month = 1; month <= values.size(); month++) {
                series.getData().add(new XYChart.Data<>("T" + month, values.get(month - 1)));
            }
            var axis = (NumberAxis) series.getChart().getYAxis();
            long peak = Collections.max(values);
            double step = Math.max(1, Math.ceil(peak / 5.0));
            axis.setUpperBound(Math.max(step, Math.ceil((peak + 1.0) / step) * step));
            axis.setTickUnit(step);
            renderChartStats(pane, values, registration, year);
        }));
    }

    private static void renderChartStats(ChartPane pane, List<Long> values, boolean registration, int year) {
        long peak = Collections.max(values);
        long total = values.stream().mapToLong(Long::longValue).sum();
        long nonempty = values.stream().filter(count -> count > 0).count();
        int peakMonth = values.indexOf(peak) + 1;
        var peakStat = new ChartPane.Stat("Cao nhất", peak == 0 ? "0" : number(peak) + " · T" + peakMonth);
        if (registration) {
            var average = NumberFormat.getNumberInstance(VIETNAMESE);
            average.setMaximumFractionDigits(1);
            pane.setStats(new ChartPane.Stat("Tổng năm", number(total)), peakStat,
                new ChartPane.Stat("Trung bình", average.format(total / 12.0) + " / tháng"));
        } else {
            pane.setStats(new ChartPane.Stat("Tháng 12", number(values.getLast())), peakStat,
                new ChartPane.Stat("Tháng có hoạt động", nonempty + "/12"));
        }
        String caption;
        if (peak == 0) {
            caption = "Năm " + year + " chưa có " + (registration ? "đăng ký mới." : "người mở ứng dụng.");
        } else {
            String metricLabel = registration ? " đăng ký" : " người mở ứng dụng";
            int peakMonths = Collections.frequency(values, peak);
            caption = peakMonths == 1
                ? "T" + peakMonth + " có số cao nhất năm " + year + " với " + number(peak) + metricLabel + "."
                : peakMonths + " tháng cùng đạt mức cao nhất năm " + year + " với " + number(peak) + metricLabel + ".";
        }
        pane.setInsight(nonempty + "/12", caption, false);
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(VIETNAMESE).format(value);
    }

    private CategoryAxis createMonthAxis() {
        CategoryAxis axis = new CategoryAxis();
        axis.setCategories(javafx.collections.FXCollections.observableArrayList(
            java.util.stream.IntStream.rangeClosed(1, 12).mapToObj(month -> "T" + month).toList()));
        axis.setTickLabelGap(4);
        axis.setAnimated(false);
        return axis;
    }

    private void configureNumberAxis(NumberAxis axis) {
        axis.setAutoRanging(false);
        axis.setLowerBound(0);
        axis.setUpperBound(1);
        axis.setTickUnit(1);
        axis.setMinorTickVisible(false);
        axis.setTickLabelFormatter(new javafx.util.StringConverter<>() {
            @Override public String toString(Number value) {
                return value.doubleValue() == value.longValue() ? number(value.longValue()) : "";
            }
            @Override public Number fromString(String text) {
                return Long.parseLong(text);
            }
        });
        axis.setAnimated(false);
    }

    private void populateUserList(
        VBox container,
        List<DashboardUser> users
    ) {
        if (users.isEmpty()) {
            showListMessage(container, "Chưa có dữ liệu.");
            return;
        }
        container.getChildren().clear();

        for (int index = 0; index < users.size(); index++) {
            container.getChildren().add(
                createUserRow(users.get(index), index)
            );
        }
    }

    private HBox createUserRow(
        DashboardUser user,
        int colorIndex
    ) {
        Label avatar = new Label(user.initials());
        avatar.getStyleClass().addAll(
            "dashboard-user-avatar",
            "dashboard-avatar-" + (colorIndex % 4)
        );

        Label name = new Label(user.name());
        name.getStyleClass().add("dashboard-user-name");

        Label username = new Label("@" + user.username());
        username.getStyleClass().add("dashboard-user-username");

        VBox identity = new VBox(3, name, username);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label meta = new Label(user.meta());
        meta.getStyleClass().add("dashboard-user-meta");

        Label status = new Label(user.status());
        status.getStyleClass().addAll(
            "dashboard-user-status",
            user.statusClass()
        );

        VBox summary = new VBox(5, meta, status);
        summary.setAlignment(Pos.CENTER_RIGHT);

        HBox row = new HBox(
            10,
            avatar,
            identity,
            spacer,
            summary
        );
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("dashboard-user-row");
        return row;
    }

    private static void showListMessage(VBox container, String message) {
        var label = new Label(message);
        label.getStyleClass().add("dashboard-user-meta");
        container.getChildren().setAll(label);
    }

    private static DashboardUser dashboardUser(UserRow user, LocalDateTime timestamp) {
        boolean locked = user.getStatus() == UserRow.Status.LOCKED;
        return new DashboardUser(user.getInitials(), user.getFullName(), user.getUsername(), ROW_DATE.format(timestamp),
            locked ? "Đã khóa" : "Tài khoản hoạt động",
            locked ? "dashboard-status-locked" : "dashboard-status-active");
    }

    private record DashboardUser(
        String initials,
        String name,
        String username,
        String meta,
        String status,
        String statusClass
    ) {
    }
}
