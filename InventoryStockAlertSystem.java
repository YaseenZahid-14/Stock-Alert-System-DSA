import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class InventoryStockAlertSystem {

    private static final int LOW_LIMIT = 5;

    private final ProductLinkedList products = new ProductLinkedList();
    private final AlertQueue alerts = new AlertQueue();
    private final ActivityStack activities = new ActivityStack();
    private final Salesdat sales = new Salesdat();
    private double todaySales = 0.0;

    public static void main(String[] args) throws IOException {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        new InventoryStockAlertSystem().startServer(port);
    }

    private void startServer(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/", this::handleApi);
        server.createContext("/", this::serveFrontend);
        server.start();
        System.out.println("Stock Alert System: http://localhost:" + port);
    }

    private void handleApi(HttpExchange exchange) throws IOException {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null
                && (origin.equals("null")
                    || origin.matches("^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?$"))) {
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
            exchange.getResponseHeaders().set("Vary", "Origin");
            exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
            exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        }
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }

        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();

            if (method.equals("GET") && path.equals("/api/products")) {
                String search = queryValue(query, "search");
                String filter = queryValue(query, "filter");
                String sort = queryValue(query, "sort");
                Product[] result = search == null || search.isEmpty()
                    ? products.toArray()
                    : searchProducts(search);
                if (filter != null && !filter.isEmpty()) {
                    result = filterProducts(result, filter);
                }
                if ("name".equals(sort) || "quantity".equals(sort)) {
                    result = sortProducts(result, "name".equals(sort));
                }
                sendJson(exchange, 200, productsJson(result));
            } else if (method.equals("POST") && path.equals("/api/products")) {
                String body = readBody(exchange);
                Product product = addProduct(
                    jsonString(body, "name"),
                    jsonString(body, "category"),
                    jsonDouble(body, "price"),
                    jsonInt(body, "quantity")
                );
                sendJson(exchange, 201, productJson(product));
            } else if (method.equals("DELETE") && path.startsWith("/api/products/")) {
                int id = pathId(path);
                if (!removeProduct(id)) {
                    sendError(exchange, 404, "Product not found.");
                } else {
                    sendJson(exchange, 200, "{\"success\":true}");
                }
            } else if (method.equals("POST") && path.matches("/api/products/[0-9]+/stock")) {
                int id = pathId(path);
                Product product = updateExistingStock(id, jsonInt(readBody(exchange), "quantity"));
                sendJson(exchange, 200, productJson(product));
            } else if (method.equals("POST") && path.matches("/api/products/[0-9]+/sell")) {
                int id = pathId(path);
                double total = sellProduct(id, jsonInt(readBody(exchange), "quantity"));
                sendJson(exchange, 200, "{\"total\":" + total + "}");
            } else if (method.equals("GET") && path.equals("/api/overview")) {
                sendJson(exchange, 200, overviewJson());
            } else if (method.equals("GET") && path.equals("/api/history")) {
                sendJson(exchange, 200, historyJson());
            } else if (method.equals("DELETE") && path.equals("/api/history/alerts")) {
                alerts.clear();
                activities.push("Cleared stock alert history");
                sendJson(exchange, 200, "{\"success\":true}");
            } else {
                sendError(exchange, 404, "API route not found.");
            }
        } catch (IllegalArgumentException e) {
            sendError(exchange, 400, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace(System.err);
            sendError(exchange, 500, "The request could not be completed.");
        }
    }

    private Product addProduct(String name, String category,
                               double price, int quantity) {
        name = name.trim();
        category = category.trim();
        if (name.isEmpty() || category.isEmpty() || price < 0 || quantity < 0) {
            throw new IllegalArgumentException("Enter valid product details and values.");
        }
        if (products.searchByName(name) != null) {
            throw new IllegalArgumentException("Product already exists.");
        }

        Product product = new Product(name, category, price, quantity);
        products.add(product);
        activities.push("Added product: " + name);
        checkStock(name, quantity);
        return product;
    }

    private Product updateExistingStock(int id, int quantity) {
        Product product = products.findById(id);
        if (product == null) {
            throw new IllegalArgumentException("Product not found.");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("Enter a quantity greater than zero.");
        }

        product.addQuantity(quantity);
        activities.push("Stock updated: " + product.getName()
            + " | Added: " + quantity
            + " | New Stock: " + product.getQuantity());
        checkStock(product.getName(), product.getQuantity());
        return product;
    }

    private double sellProduct(int id, int soldQuantity) {
        Product product = products.findById(id);
        if (product == null) {
            throw new IllegalArgumentException("Product not found.");
        }
        if (soldQuantity <= 0) {
            throw new IllegalArgumentException("Enter a valid sale quantity.");
        }
        if (soldQuantity > product.getQuantity()) {
            throw new IllegalArgumentException(
                "Not enough stock. Available: " + product.getQuantity());
        }

        double total = soldQuantity * product.getPrice();
        product.reduceQuantity(soldQuantity);
        todaySales += total;
        Sale sale = new Sale(product.getName(), soldQuantity, product.getPrice());
        sales.enqueue(sale);
        activities.push("Sold " + soldQuantity + " x " + product.getName());
        checkStock(product.getName(), product.getQuantity());
        return total;
    }

    private void checkStock(String name, int quantity) {
        if (quantity == 0) {
            alerts.enqueue("OUT OF STOCK: " + name);
        } else if (quantity <= LOW_LIMIT) {
            alerts.enqueue("LOW STOCK: " + name + " - Remaining: " + quantity);
        }
    }

    private boolean removeProduct(int id) {
        Product product = products.findById(id);
        if (product == null || !products.removeById(id)) {
            return false;
        }
        activities.push("Removed product: " + product.getName());
        return true;
    }

    private Product[] searchProducts(String name) {
        Product product = products.searchByName(name);
        return product == null ? new Product[0] : new Product[]{product};
    }

    private Product[] filterProducts(Product[] all, String status) {
        List<Product> result = new ArrayList<>();
        for (Product product : all) {
            if (product.getStatus().equalsIgnoreCase(status)) {
                result.add(product);
            }
        }
        return result.toArray(new Product[0]);
    }

    private Product[] sortProducts(Product[] list, boolean byName) {
        for (int i = 0; i < list.length - 1; i++) {
            for (int j = 0; j < list.length - i - 1; j++) {
                boolean swap = byName
                    ? list[j].getName().compareToIgnoreCase(list[j + 1].getName()) > 0
                    : list[j].getQuantity() > list[j + 1].getQuantity();
                if (swap) {
                    Product temporary = list[j];
                    list[j] = list[j + 1];
                    list[j + 1] = temporary;
                }
            }
        }
        return list;
    }

    private String overviewJson() {
        Product[] all = products.toArray();
        int lowStock = 0;
        for (Product product : all) {
            if (!"AVAILABLE".equals(product.getStatus())) {
                lowStock++;
            }
        }
        return "{\"productCount\":" + products.size()
            + ",\"lowStockCount\":" + lowStock
            + ",\"todaySales\":" + todaySales + "}";
    }

    private String historyJson() {
        StringBuilder json = new StringBuilder("{\"sales\":[");
        List<Sale> allSales = sales.getAll();
        for (int i = 0; i < allSales.size(); i++) {
            if (i > 0) json.append(',');
            Sale sale = allSales.get(i);
            json.append("{\"productName\":\"").append(escape(sale.getProductName()))
                .append("\",\"quantity\":").append(sale.getQuantity())
                .append(",\"unitPrice\":").append(sale.getUnitPrice())
                .append(",\"totalAmount\":").append(sale.getTotalAmount())
                .append(",\"dateTime\":\"").append(escape(sale.getDateTime().toString()))
                .append("\"}");
        }
        json.append("],\"alerts\":[");
        appendStrings(json, alerts.getAll());
        json.append("],\"activities\":[");
        appendStrings(json, activities.getAll());
        return json.append("],\"todaySales\":").append(todaySales).append('}').toString();
    }

    private void appendStrings(StringBuilder json, List<String> values) {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) json.append(',');
            json.append('"').append(escape(values.get(i))).append('"');
        }
    }

    private String productsJson(Product[] list) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < list.length; i++) {
            if (i > 0) json.append(',');
            json.append(productJson(list[i]));
        }
        return json.append(']').toString();
    }

    private String productJson(Product product) {
        return "{\"id\":" + product.getId()
            + ",\"name\":\"" + escape(product.getName())
            + "\",\"category\":\"" + escape(product.getCategory())
            + "\",\"price\":" + product.getPrice()
            + ",\"quantity\":" + product.getQuantity()
            + ",\"status\":\"" + product.getStatus() + "\"}";
    }

    private void serveFrontend(HttpExchange exchange) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Only GET is supported.");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        Path root = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path file = root.resolve(path.equals("/") ? "index.html" : path.substring(1)).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            sendError(exchange, 404, "Frontend file not found.");
            return;
        }
        String contentType = file.toString().endsWith(".html")
            ? "text/html; charset=UTF-8" : "text/plain; charset=UTF-8";
        byte[] response = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }

    private String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private int pathId(String path) {
        String[] parts = path.split("/");
        try {
            return Integer.parseInt(parts[3]);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid product ID.");
        }
    }

    private String queryValue(String query, String key) {
        if (query == null) return null;
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && pair[0].equals(key)) {
                return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private String jsonString(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + Pattern.quote(key)
            + "\"\\s*:\\s*\"((?:\\\\.|[^\"])*)\"").matcher(json);
        if (!matcher.find()) {
            throw new IllegalArgumentException(key + " is required.");
        }
        return matcher.group(1).replace("\\\"", "\"")
            .replace("\\\\", "\\").trim();
    }

    private double jsonDouble(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + Pattern.quote(key)
            + "\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)").matcher(json);
        if (!matcher.find()) throw new IllegalArgumentException(key + " must be a number.");
        try {
            double value = Double.parseDouble(matcher.group(1));
            if (!Double.isFinite(value)) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a valid number.");
        }
    }

    private int jsonInt(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + Pattern.quote(key)
            + "\"\\s*:\\s*(-?[0-9]+)").matcher(json);
        if (!matcher.find()) throw new IllegalArgumentException(key + " must be a whole number.");
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " is outside the valid range.");
        }
    }

    private void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, "{\"error\":\"" + escape(message) + "\"}");
    }

    private String escape(String value) {
        return value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
    }
}
