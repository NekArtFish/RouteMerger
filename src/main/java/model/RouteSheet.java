package model;

import java.util.ArrayList;
import java.util.List;

public class RouteSheet {
    private String title;
    private String transport;
    private String driver;
    private String startTime = "";
    private String endTime = "";
    private List<RoutePoint> points = new ArrayList<>();

    public RouteSheet(String title, String transport, String driver) {
        this.title = title;
        this.transport = transport;
        this.driver = driver;
    }

    public void addPoint(RoutePoint point) {
        this.points.add(point);
    }

    public String getTitle() { return title; }
    public String getTransport() { return transport; }
    public String getDriver() { return driver; }
    public String getStartTime() { return startTime; }
    public void setStartTime(String startTime) { this.startTime = startTime; }
    public String getEndTime() { return endTime; }
    public void setEndTime(String endTime) { this.endTime = endTime; }
    public List<RoutePoint> getPoints() { return points; }
}