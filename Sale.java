import java.time.LocalDateTime;

public class Sale {

    private String productName;
    private int quantity;
    private double unitPrice;
    private double totalAmount;
    private LocalDateTime dateTime;
public Sale(String itemsname, int numofproducts,
                double perpiecevale) {

        this.productName = itemsname;
        this.quantity = numofproducts;
        this.unitPrice = perpiecevale;

        this.totalAmount = numofproducts * perpiecevale;
        this.dateTime = LocalDateTime.now();
    }

    public String getProductName() {
        return productName;
    }

    public int getQuantity() {
        return quantity;
    }

    public double getUnitPrice() {
        return unitPrice;
    }

    public double getTotalAmount() {
        return totalAmount;
    }

    public LocalDateTime getDateTime() {
        return dateTime;
    }

    @Override
    public String toString() {
        return productName
            + " | Quantity: " + quantity
            + " | Unit Price: Rs. " + unitPrice
            + " | Total: Rs. " + totalAmount
            + " | " + dateTime;
    }
}
