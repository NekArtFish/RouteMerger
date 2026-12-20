package model;

public class DeliveryItem {
    private String additionalInfo;
    private String recipient;
    private String manager;
    private String note;
    private String orderNumber;
    private String agreement;
    private double amount;
    private String displayAmount = "";

    public DeliveryItem(String additionalInfo, String recipient, String manager,
                        String note, String orderNumber, String agreement, double amount) {
        this.additionalInfo = additionalInfo;
        this.recipient = recipient;
        this.manager = manager;
        this.note = note;
        this.orderNumber = orderNumber;
        this.agreement = agreement;
        this.amount = amount;
    }

    public String getAdditionalInfo() { return additionalInfo; }
    public String getRecipient() { return recipient; }
    public String getManager() { return manager; }
    public String getNote() { return note; }
    public String getOrderNumber() { return orderNumber; }
    public String getAgreement() { return agreement; }
    public double getAmount() { return amount; }

    public String getDisplayAmount() { return displayAmount; }
    public void setDisplayAmount(String displayAmount) { this.displayAmount = displayAmount; }
}