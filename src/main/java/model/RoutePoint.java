package model;

import java.util.ArrayList;
import java.util.List;

public class RoutePoint {
    private String address;
    private List<DeliveryItem> items = new ArrayList<>();

    public RoutePoint(String address) {
        this.address = address;
    }

    public void addItem(DeliveryItem item) {
        this.items.add(item);
    }

    public String getAddress() {
        return address;
    }

    public List<DeliveryItem> getItems() {
        return items;
    }
}
