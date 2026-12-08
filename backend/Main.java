package feeapp;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class Main {
    private static final String HOST = System.getProperty("host", "127.0.0.1");
    private static final int PORT = Integer.getInteger("port", 8080);
    private static final Path DATA_FILE = Path.of("data", "fee-data.bin");
    private static final Path WEB_ROOT = Path.of("frontend");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, LoginSession> SESSIONS = new ConcurrentHashMap<>();
    private static State state;

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        state = loadState();
        HttpServer server = HttpServer.create(new InetSocketAddress(HOST, PORT), 0);
        server.createContext("/", Main::handle);
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(
                Math.max(4, Runtime.getRuntime().availableProcessors())));
        server.start();
        System.out.println("Student Fee Management System is running at http://localhost:" + PORT);
        if (HOST.equals("0.0.0.0")) {
            System.out.println("LAN access: use this computer's IPv4 address with port " + PORT + ".");
        }
    }

    private static State loadState() throws IOException {
        if (Files.exists(DATA_FILE)) {
            try (ObjectInputStream input = new ObjectInputStream(Files.newInputStream(DATA_FILE))) {
                input.setObjectInputFilter(info -> {
                    if (info.depth() > 20 || info.references() > 100_000 || info.streamBytes() > 20_000_000) {
                        return ObjectInputFilter.Status.REJECTED;
                    }
                    Class<?> type = info.serialClass();
                    if (type == null || type.isPrimitive()
                            || (type.isArray() && (type.getComponentType().isPrimitive()
                            || type.getComponentType() == Object.class))
                            || type.getName().startsWith("feeapp.")
                            || type.getName().startsWith("java.lang.")
                            || type.getName().startsWith("java.util.")) {
                        return ObjectInputFilter.Status.ALLOWED;
                    }
                    return ObjectInputFilter.Status.REJECTED;
                });
                Object saved = input.readObject();
                if (saved instanceof State loaded) {
                    return loaded;
                }
                throw new IOException("The saved data file has an unsupported format.");
            } catch (ClassNotFoundException | RuntimeException exception) {
                throw new IOException("Could not read the saved fee data.", exception);
            }
        }

        State initial = createSampleData();
        saveState(initial);
        return initial;
    }

    private static State createSampleData() throws IOException {
        State sample = new State();
        sample.users.add(new User("admin", "ADMIN", null, passwordHash(initialPassword("FEEFLOW_ADMIN_PASSWORD"))));
        sample.users.add(new User("accounts", "STAFF", null, passwordHash(initialPassword("FEEFLOW_STAFF_PASSWORD"))));
        sample.users.add(new User("student", "STUDENT", "S1001", passwordHash(initialPassword("FEEFLOW_STUDENT_PASSWORD"))));
        sample.students.add(new Student("S1001", "Sample Student 1", "B.Tech", 3, "A", "student1@example.invalid", ""));
        sample.students.add(new Student("S1002", "Sample Student 2", "B.Tech", 3, "A", "student2@example.invalid", ""));
        sample.students.add(new Student("S1003", "Sample Student 3", "BBA", 2, "B", "student3@example.invalid", ""));
        String dueDate = LocalDate.now().plusDays(27).toString();
        sample.fees.add(new Fee("F-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "S1001", "Tuition Fee", "B.Tech", 3, 6_000_000L, dueDate, LocalDateTime.now().toString()));
        sample.fees.add(new Fee("F-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "S1002", "Tuition Fee", "B.Tech", 3, 6_000_000L, dueDate, LocalDateTime.now().toString()));
        sample.fees.add(new Fee("F-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "S1003", "Tuition Fee", "BBA", 2, 4_000_000L, dueDate, LocalDateTime.now().toString()));
        Fee aaravTuition = sample.fees.get(0);
        aaravTuition.paidCents = 4_500_000L;
        sample.payments.add(new Payment("P-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                aaravTuition.id, aaravTuition.studentId, aaravTuition.paidCents, "CASH",
                "SEED-2026-001", LocalDate.now().toString(), "RCT-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-001"));
        return sample;
    }

    private static String initialPassword(String variableName) throws IOException {
        String password = System.getenv(variableName);
        if (password == null || password.length() < 8 || password.length() > 128) {
            throw new IOException("Set " + variableName + " to a password between 8 and 128 characters before first launch.");
        }
        return password;
    }

    private static void handle(HttpExchange exchange) throws IOException {
        addSecurityHeaders(exchange.getResponseHeaders());
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/api/")) {
                handleApi(exchange, path);
            } else {
                serveStatic(exchange, path);
            }
        } catch (ApiException exception) {
            sendJson(exchange, exception.status, map("error", exception.getMessage()));
        } catch (IllegalArgumentException exception) {
            sendJson(exchange, 400, map("error", exception.getMessage()));
        } catch (Exception exception) {
            exception.printStackTrace(System.err);
            sendJson(exchange, 500, map("error", "The request could not be completed. Check the server log for details."));
        } finally {
            exchange.close();
        }
    }

    private static void handleApi(HttpExchange exchange, String path) throws IOException {
        String method = exchange.getRequestMethod();
        Map<String, String> params = readParams(exchange);

        if (path.equals("/api/login") && method.equals("POST")) {
            login(exchange, params);
            return;
        }
        if (path.equals("/api/logout") && method.equals("POST")) {
            SESSIONS.remove(bearerToken(exchange));
            sendJson(exchange, 200, map("ok", true));
            return;
        }

        LoginSession session = authenticated(exchange);
        synchronized (state) {
            if (path.equals("/api/me") && method.equals("GET")) {
                sendJson(exchange, 200, map("username", session.username, "role", session.role, "studentId", session.studentId));
            } else if (path.equals("/api/profile") && method.equals("GET")) {
                sendJson(exchange, 200, profileFor(session));
            } else if (path.equals("/api/profile") && method.equals("POST")) {
                updateProfile(session, params);
                sendJson(exchange, 200, map("ok", true));
            } else if (path.equals("/api/change-password") && method.equals("POST")) {
                changePassword(session, params);
                sendJson(exchange, 200, map("ok", true));
            } else if (path.equals("/api/dashboard") && method.equals("GET")) {
                sendJson(exchange, 200, dashboard(session));
            } else if (path.equals("/api/students") && method.equals("GET")) {
                requireRole(session, "ADMIN", "STAFF");
                sendJson(exchange, 200, students(params.get("q")));
            } else if (path.equals("/api/students") && method.equals("POST")) {
                requireRole(session, "ADMIN", "STAFF");
                addStudent(params);
                sendJson(exchange, 201, map("ok", true));
            } else if (path.equals("/api/students/credentials") && method.equals("POST")) {
                requireRole(session, "ADMIN", "STAFF");
                updateStudentCredentials(params);
                sendJson(exchange, 200, map("ok", true));
            } else if (path.equals("/api/staff") && method.equals("GET")) {
                requireRole(session, "ADMIN");
                sendJson(exchange, 200, staffUsers());
            } else if (path.equals("/api/staff") && method.equals("POST")) {
                requireRole(session, "ADMIN");
                addStaff(params);
                sendJson(exchange, 201, map("ok", true));
            } else if (path.equals("/api/fees") && method.equals("GET")) {
                sendJson(exchange, 200, feesFor(session));
            } else if (path.equals("/api/fees") && method.equals("POST")) {
                requireRole(session, "ADMIN", "STAFF");
                sendJson(exchange, 201, addFeeStructure(params));
            } else if (path.equals("/api/payments") && method.equals("GET")) {
                sendJson(exchange, 200, paymentsFor(session));
            } else if (path.equals("/api/payments") && method.equals("POST")) {
                requireRole(session, "ADMIN", "STAFF");
                sendJson(exchange, 201, recordPayment(params));
            } else if (path.equals("/api/reports") && method.equals("GET")) {
                requireRole(session, "ADMIN", "STAFF");
                sendJson(exchange, 200, report());
            } else {
                throw new ApiException(404, "API endpoint not found.");
            }
        }
    }

    private static void login(HttpExchange exchange, Map<String, String> params) throws IOException {
        String username = required(params, "username").trim().toLowerCase(Locale.ROOT);
        String password = required(params, "password");
        String role = required(params, "role").toUpperCase(Locale.ROOT);
        if (!List.of("STUDENT", "STAFF", "ADMIN").contains(role)) {
            throw new ApiException(400, "Choose a valid account type.");
        }
        synchronized (state) {
            for (User user : state.users) {
                if (user.username.equals(username) && user.role.equals(role)
                        && verifyPassword(password, user.passwordHash)) {
                    String token = createSession(user);
                    sendJson(exchange, 200, map("token", token, "username", user.username, "role", user.role,
                            "studentId", user.studentId));
                    return;
                }
            }
        }
        throw new ApiException(401, "Username or password is incorrect.");
    }

    private static String createSession(User user) {
        String token = UUID.randomUUID().toString() + UUID.randomUUID();
        SESSIONS.put(token, new LoginSession(user.username, user.role, user.studentId,
                System.currentTimeMillis() + 8L * 60 * 60 * 1000));
        return token;
    }

    private static Object dashboard(LoginSession session) {
        List<Fee> visibleFees = visibleFees(session);
        List<Payment> visiblePayments = visiblePayments(session);
        long total = visibleFees.stream().mapToLong(fee -> fee.totalCents).sum();
        long paid = visibleFees.stream().mapToLong(fee -> fee.paidCents).sum();
        long overdue = visibleFees.stream().filter(fee -> fee.totalCents > fee.paidCents
                && LocalDate.parse(fee.dueDate).isBefore(LocalDate.now())).count();
        List<Object> recent = visiblePayments.stream()
                .sorted((first, second) -> second.date.compareTo(first.date))
                .limit(5)
                .map(payment -> paymentView(payment, true))
                .toList();
        return map("studentCount", session.role.equals("STUDENT") ? 1 : state.students.size(),
                "totalFees", money(total), "collected", money(paid), "pending", money(total - paid),
                "overdueCount", overdue, "recentPayments", recent);
    }

    private static List<Object> students(String query) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Object> result = new ArrayList<>();
        for (Student student : state.students) {
            if (needle.isEmpty() || (student.id + " " + student.name + " " + student.course + " "
                    + student.email).toLowerCase(Locale.ROOT).contains(needle)) {
                result.add(studentView(student));
            }
        }
        return result;
    }

    private static void addStudent(Map<String, String> params) throws IOException {
        createStudentAccount(params);
        saveState(state);
    }

    private static void updateStudentCredentials(Map<String, String> params) throws IOException {
        String studentId = required(params, "studentId").trim().toUpperCase(Locale.ROOT);
        String username = required(params, "username").trim().toLowerCase(Locale.ROOT);
        String password = params.getOrDefault("password", "");
        if (!username.matches("[a-z0-9._-]{3,40}")) {
            throw new ApiException(400, "Enter a valid student username.");
        }
        if (!password.isEmpty() && (password.length() < 8 || password.length() > 128)) {
            throw new ApiException(400, "The new password must be at least 8 characters.");
        }
        Student student = findStudent(studentId);
        if (student == null) {
            throw new ApiException(404, "Student profile could not be found.");
        }
        User user = state.users.stream()
                .filter(candidate -> candidate.role.equals("STUDENT") && studentId.equals(candidate.studentId))
                .findFirst().orElseThrow(() -> new ApiException(404, "Student login could not be found."));
        if (state.users.stream().anyMatch(candidate -> candidate != user && candidate.username.equals(username))) {
            throw new ApiException(409, "That login username is already in use.");
        }

        user.username = username;
        if (!password.isEmpty()) {
            user.passwordHash = passwordHash(password);
        }
        SESSIONS.entrySet().removeIf(entry -> entry.getValue().role.equals("STUDENT")
                && studentId.equals(entry.getValue().studentId));
        saveState(state);
    }

    private static List<Object> staffUsers() {
        List<Object> result = new ArrayList<>();
        for (User user : state.users) {
            if (user.role.equals("STAFF")) {
                result.add(map("username", user.username, "role", user.role,
                        "name", user.name == null ? "" : user.name,
                        "email", user.email == null ? "" : user.email,
                        "phone", user.phone == null ? "" : user.phone));
            }
        }
        return result;
    }

    private static void addStaff(Map<String, String> params) throws IOException {
        String username = required(params, "username").trim().toLowerCase(Locale.ROOT);
        String name = required(params, "name").trim();
        String email = required(params, "email").trim();
        String phone = required(params, "phone").trim();
        String password = required(params, "password");
        if (!username.matches("[a-z0-9._-]{3,40}") || name.isEmpty() || name.length() > 100
                || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || phone.isEmpty() || phone.length() > 30
                || password.length() < 8 || password.length() > 128) {
            throw new ApiException(400, "Enter valid staff details and a password with at least 8 characters.");
        }
        if (state.users.stream().anyMatch(user -> user.username.equals(username))) {
            throw new ApiException(409, "That login username is already in use.");
        }
        if (state.students.stream().anyMatch(student -> student.email.equalsIgnoreCase(email))
                || state.users.stream().anyMatch(user -> user.role.equals("STAFF")
                && user.email != null && user.email.equalsIgnoreCase(email))) {
            throw new ApiException(409, "An account with that email address already exists.");
        }
        state.users.add(new User(username, "STAFF", null, passwordHash(password), name, email, phone));
        saveState(state);
    }

    private static Object profileFor(LoginSession session) {
        User user = state.users.stream()
                .filter(candidate -> candidate.username.equals(session.username) && candidate.role.equals(session.role))
                .findFirst().orElse(null);
        if (user == null) {
            throw new ApiException(404, "Profile could not be found.");
        }
        if (session.role.equals("STUDENT")) {
            Student student = findStudent(session.studentId);
            return map("username", user.username, "role", user.role,
                    "name", student == null ? "" : student.name,
                    "email", student == null ? "" : student.email,
                    "phone", student == null ? "" : student.phone);
        }
        return map("username", user.username, "role", user.role,
                "name", user.name == null ? "" : user.name,
                "email", user.email == null ? "" : user.email,
                "phone", user.phone == null ? "" : user.phone);
    }

    private static void updateProfile(LoginSession session, Map<String, String> params) throws IOException {
        String username = required(params, "username").trim().toLowerCase(Locale.ROOT);
        String password = params.getOrDefault("password", "").trim();
        if (!username.matches("[a-z0-9._-]{3,40}")) {
            throw new ApiException(400, "Enter a valid username.");
        }
        if (!password.isEmpty() && (password.length() < 8 || password.length() > 128)) {
            throw new ApiException(400, "The new password must be at least 8 characters.");
        }
        if (state.users.stream().anyMatch(user -> !user.username.equals(session.username)
                && user.username.equals(username))) {
            throw new ApiException(409, "That login username is already in use.");
        }

        int userIndex = -1;
        for (int index = 0; index < state.users.size(); index++) {
            User user = state.users.get(index);
            if (user.username.equals(session.username) && user.role.equals(session.role)) {
                userIndex = index;
                break;
            }
        }
        if (userIndex < 0) {
            throw new ApiException(404, "Profile could not be found.");
        }

        User current = state.users.get(userIndex);

        if (session.role.equals("STUDENT")) {
            Student student = findStudent(session.studentId);
            if (student == null) {
                throw new ApiException(404, "Student profile could not be found.");
            }
            String name = required(params, "name").trim();
            String email = required(params, "email").trim();
            String phone = required(params, "phone").trim();
            if (name.length() > 100 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
                    || phone.length() > 30) {
                throw new ApiException(400, "Please enter valid profile details.");
            }
            if (state.students.stream().anyMatch(candidate -> candidate != student
                    && candidate.email.equalsIgnoreCase(email))) {
                throw new ApiException(409, "An account with that email address already exists.");
            }
            student.name = name;
            student.email = email;
            student.phone = phone;
        } else if (session.role.equals("STAFF")) {
            String name = required(params, "name").trim();
            String email = required(params, "email").trim();
            String phone = required(params, "phone").trim();
            if (name.isEmpty() || name.length() > 100
                    || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
                    || phone.isEmpty() || phone.length() > 30) {
                throw new ApiException(400, "Please enter valid profile details.");
            }
            if (state.students.stream().anyMatch(student -> student.email.equalsIgnoreCase(email))
                    || state.users.stream().anyMatch(candidate -> candidate != current
                    && candidate.role.equals("STAFF") && candidate.email != null
                    && candidate.email.equalsIgnoreCase(email))) {
                throw new ApiException(409, "An account with that email address already exists.");
            }
            current.name = name;
            current.email = email;
            current.phone = phone;
        }

        current.username = username;
        if (!password.isEmpty()) {
            current.passwordHash = passwordHash(password);
        }
        session.username = username;
        saveState(state);
    }

    private static void changePassword(LoginSession session, Map<String, String> params) throws IOException {
        String currentPassword = required(params, "currentPassword");
        String newPassword = required(params, "newPassword");
        String confirmPassword = required(params, "confirmPassword");

        if (!newPassword.equals(confirmPassword)) {
            throw new ApiException(400, "New passwords do not match.");
        }
        if (newPassword.length() < 8 || newPassword.length() > 128) {
            throw new ApiException(400, "The new password must be at least 8 characters.");
        }

        int userIndex = -1;
        for (int index = 0; index < state.users.size(); index++) {
            User user = state.users.get(index);
            if (user.username.equals(session.username) && user.role.equals(session.role)) {
                userIndex = index;
                break;
            }
        }
        if (userIndex < 0) {
            throw new ApiException(404, "Profile could not be found.");
        }

        User current = state.users.get(userIndex);
        if (!verifyPassword(currentPassword, current.passwordHash)) {
            throw new ApiException(400, "The current password is incorrect.");
        }
        current.passwordHash = passwordHash(newPassword);
        saveState(state);
    }

    private static User createStudentAccount(Map<String, String> params) {
        String id = required(params, "id").trim().toUpperCase(Locale.ROOT);
        String name = required(params, "name").trim();
        String course = required(params, "course").trim();
        int year = integerParam(params, "year", 1, 10);
        String section = required(params, "section").trim();
        String email = required(params, "email").trim();
        String phone = required(params, "phone").trim();
        String username = required(params, "username").trim().toLowerCase(Locale.ROOT);
        String password = required(params, "password");
        if (id.length() > 24 || name.length() > 100 || course.length() > 80 || section.length() > 20
                || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || phone.length() > 30
                || !username.matches("[a-z0-9._-]{3,40}") || password.length() < 8 || password.length() > 128) {
            throw new ApiException(400, "Please enter valid student details.");
        }
        if (findStudent(id) != null) {
            throw new ApiException(409, "A student with that ID already exists.");
        }
        if (state.users.stream().anyMatch(user -> user.username.equals(username))) {
            throw new ApiException(409, "That login username is already in use.");
        }
        if (state.students.stream().anyMatch(student -> student.email.equalsIgnoreCase(email))) {
            throw new ApiException(409, "An account with that email address already exists.");
        }
        Student student = new Student(id, name, course, year, section, email, phone);
        User user = new User(username, "STUDENT", id, passwordHash(password));
        state.students.add(student);
        state.users.add(user);
        createFeeRecordsForStudent(student);
        return user;
    }

    private static void createFeeRecordsForStudent(Student student) {
        Map<String, Fee> templates = new LinkedHashMap<>();
        for (Fee fee : state.fees) {
            if (fee.course.equalsIgnoreCase(student.course) && fee.year == student.year) {
                templates.putIfAbsent(fee.category.toLowerCase(Locale.ROOT), fee);
            }
        }
        for (Fee template : templates.values()) {
            String id = "F-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT)
                    + "-" + student.id;
            state.fees.add(new Fee(id, student.id, template.category, student.course, student.year,
                    template.totalCents, template.dueDate, LocalDateTime.now().toString()));
        }
    }

    private static Object addFeeStructure(Map<String, String> params) throws IOException {
        String course = required(params, "course").trim();
        String category = required(params, "category").trim();
        int year = integerParam(params, "year", 1, 10);
        long amount = moneyCents(required(params, "amount"));
        String dueDate = required(params, "dueDate");
        try {
            LocalDate.parse(dueDate);
        } catch (RuntimeException exception) {
            throw new ApiException(400, "Enter a valid fee due date.");
        }
        if (amount <= 0 || amount > 100_000_000_00L || category.length() > 80 || course.length() > 80) {
            throw new ApiException(400, "Enter a valid fee category, course, and positive amount.");
        }
        List<Student> matching = state.students.stream()
                .filter(student -> student.course.equalsIgnoreCase(course) && student.year == year).toList();
        if (matching.isEmpty()) {
            throw new ApiException(400, "There are no students in that course and year.");
        }
        for (Fee fee : state.fees) {
            if (fee.course.equalsIgnoreCase(course) && fee.year == year && fee.category.equalsIgnoreCase(category)) {
                throw new ApiException(409, "That fee category already exists for this course and year.");
            }
        }
        String structureId = "F-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        for (Student student : matching) {
            state.fees.add(new Fee(structureId + "-" + student.id, student.id, category, course,
                    year, amount, dueDate, LocalDateTime.now().toString()));
        }
        saveState(state);
        return map("createdFor", matching.size(), "category", category);
    }

    private static Object recordPayment(Map<String, String> params) throws IOException {
        String feeId = required(params, "feeId");
        Fee fee = findFee(feeId);
        if (fee == null) {
            throw new ApiException(404, "Fee record not found.");
        }
        long amount = moneyCents(required(params, "amount"));
        String mode = required(params, "mode").toUpperCase(Locale.ROOT);
        String reference = params.getOrDefault("reference", "").trim();
        if (amount <= 0 || amount > fee.totalCents - fee.paidCents) {
            throw new ApiException(400, "Payment must be greater than zero and no more than the pending amount.");
        }
        if (!List.of("CASH", "CARD", "BANK TRANSFER", "CHEQUE", "OTHER").contains(mode)) {
            throw new ApiException(400, "Choose a valid payment mode.");
        }
        if (reference.length() > 80) {
            throw new ApiException(400, "The transaction reference is too long.");
        }
        if (!reference.isEmpty() && state.payments.stream().anyMatch(payment -> payment.reference.equalsIgnoreCase(reference))) {
            throw new ApiException(409, "That transaction reference has already been recorded.");
        }
        fee.paidCents += amount;
        String paymentId = "P-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        String receiptId = "RCT-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-"
                + UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
        Payment payment = new Payment(paymentId, fee.id, fee.studentId, amount, mode, reference,
                LocalDate.now().toString(), receiptId);
        state.payments.add(payment);
        saveState(state);
        return paymentView(payment, true);
    }

    private static List<Object> feesFor(LoginSession session) {
        List<Object> result = new ArrayList<>();
        for (Fee fee : visibleFees(session)) {
            Student student = findStudent(fee.studentId);
            long pending = fee.totalCents - fee.paidCents;
            result.add(map("id", fee.id, "studentId", fee.studentId,
                    "studentName", student == null ? "" : student.name, "course", fee.course,
                    "year", fee.year, "category", fee.category, "amount", money(fee.totalCents),
                    "paid", money(fee.paidCents), "pending", money(pending), "dueDate", fee.dueDate,
                    "status", pending == 0 ? "PAID" : LocalDate.parse(fee.dueDate).isBefore(LocalDate.now())
                            ? "OVERDUE" : fee.paidCents > 0 ? "PARTIAL" : "PENDING"));
        }
        return result;
    }

    private static List<Object> paymentsFor(LoginSession session) {
        return visiblePayments(session).stream()
                .sorted((first, second) -> second.date.compareTo(first.date))
                .map(payment -> paymentView(payment, true)).toList();
    }

    private static Object paymentView(Payment payment, boolean includeStudent) {
        Student student = findStudent(payment.studentId);
        Fee fee = findFee(payment.feeId);
        Map<String, Object> view = map("id", payment.id, "feeId", payment.feeId, "studentId", payment.studentId,
                "amount", money(payment.amountCents), "mode", payment.mode, "reference", payment.reference,
                "date", payment.date, "receiptId", payment.receiptId,
                "category", fee == null ? "" : fee.category);
        if (includeStudent) {
            view.put("studentName", student == null ? "" : student.name);
        }
        return view;
    }

    private static Object report() {
        long collected = state.payments.stream().mapToLong(payment -> payment.amountCents).sum();
        long pending = state.fees.stream().mapToLong(fee -> fee.totalCents - fee.paidCents).sum();
        long overdue = state.fees.stream().filter(fee -> fee.totalCents > fee.paidCents
                && LocalDate.parse(fee.dueDate).isBefore(LocalDate.now())).count();
        Map<String, Long> totals = new LinkedHashMap<>();
        for (Fee fee : state.fees) {
            totals.merge(fee.category, fee.totalCents, Long::sum);
        }
        List<Object> categories = new ArrayList<>();
        totals.forEach((category, amount) -> categories.add(map("category", category, "amount", money(amount))));
        return map("studentCount", state.students.size(), "feeRecordCount", state.fees.size(),
                "paymentCount", state.payments.size(), "collected", money(collected),
                "pending", money(pending), "overdueCount", overdue, "byCategory", categories);
    }

    private static List<Fee> visibleFees(LoginSession session) {
        if (session.role.equals("STUDENT")) {
            return state.fees.stream().filter(fee -> fee.studentId.equals(session.studentId)).toList();
        }
        return state.fees;
    }

    private static List<Payment> visiblePayments(LoginSession session) {
        if (session.role.equals("STUDENT")) {
            return state.payments.stream().filter(payment -> payment.studentId.equals(session.studentId)).toList();
        }
        return state.payments;
    }

    private static Object studentView(Student student) {
        String username = state.users.stream()
                .filter(user -> user.role.equals("STUDENT") && student.id.equals(user.studentId))
                .map(user -> user.username).findFirst().orElse("");
        return map("id", student.id, "name", student.name, "course", student.course, "year", student.year,
                "section", student.section, "email", student.email, "phone", student.phone,
                "username", username);
    }

    private static Student findStudent(String id) {
        return state.students.stream().filter(student -> student.id.equals(id)).findFirst().orElse(null);
    }

    private static Fee findFee(String id) {
        return state.fees.stream().filter(fee -> fee.id.equals(id)).findFirst().orElse(null);
    }

    private static LoginSession authenticated(HttpExchange exchange) {
        String token = bearerToken(exchange);
        LoginSession session = SESSIONS.get(token);
        if (session == null || session.expiresAt < System.currentTimeMillis()) {
            SESSIONS.remove(token);
            throw new ApiException(401, "Please sign in to continue.");
        }
        return session;
    }

    private static String bearerToken(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
    }

    private static void requireRole(LoginSession session, String... allowed) {
        if (!Arrays.asList(allowed).contains(session.role)) {
            throw new ApiException(403, "You do not have permission to perform this action.");
        }
    }

    private static Map<String, String> readParams(HttpExchange exchange) throws IOException {
        String raw;
        if (exchange.getRequestMethod().equals("GET")) {
            raw = exchange.getRequestURI().getRawQuery();
        } else {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            exchange.getRequestBody().transferTo(body);
            if (body.size() > 16_384) {
                throw new ApiException(413, "Request is too large.");
            }
            raw = body.toString(StandardCharsets.UTF_8);
        }
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (String item : raw.split("&")) {
            String[] pair = item.split("=", 2);
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = pair.length > 1 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
            params.put(key, value);
        }
        return params;
    }

    private static String required(Map<String, String> params, String key) {
        String value = params.get(key);
        if (value == null || value.isBlank()) {
            throw new ApiException(400, "Missing required field: " + key + ".");
        }
        return value;
    }

    private static int integerParam(Map<String, String> params, String key, int minimum, int maximum) {
        try {
            int value = Integer.parseInt(required(params, key));
            if (value < minimum || value > maximum) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new ApiException(400, "Enter a valid value for " + key + ".");
        }
    }

    private static long moneyCents(String input) {
        try {
            return new BigDecimal(input).setScale(2, java.math.RoundingMode.UNNECESSARY)
                    .movePointRight(2).longValueExact();
        } catch (NumberFormatException | ArithmeticException exception) {
            throw new ApiException(400, "Enter a valid amount with no more than two decimal places.");
        }
    }

    private static BigDecimal money(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }

    private static void saveState(State updated) throws IOException {
        Files.createDirectories(DATA_FILE.getParent());
        Path temporary = DATA_FILE.resolveSibling(DATA_FILE.getFileName() + ".tmp");
        try (ObjectOutputStream output = new ObjectOutputStream(Files.newOutputStream(temporary))) {
            output.writeObject(updated);
        }
        try {
            Files.move(temporary, DATA_FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temporary, DATA_FILE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String passwordHash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] hash = derive(password, salt);
        return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(hash);
    }

    private static boolean verifyPassword(String password, String encoded) {
        String[] parts = encoded.split(":", 2);
        if (parts.length != 2) {
            return false;
        }
        byte[] salt = Base64.getDecoder().decode(parts[0]);
        byte[] expected = Base64.getDecoder().decode(parts[1]);
        return java.security.MessageDigest.isEqual(expected, derive(password, salt));
    }

    private static byte[] derive(String password, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 120_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Password hashing is unavailable.", exception);
        } finally {
            spec.clearPassword();
        }
    }

    private static void serveStatic(HttpExchange exchange, String requestPath) throws IOException {
        if (!exchange.getRequestMethod().equals("GET")) {
            throw new ApiException(405, "Method not allowed.");
        }
        String filename = requestPath.equals("/") ? "index.html" : requestPath.substring(1);
        if (!filename.equals("index.html")) {
            sendText(exchange, 404, "Not found.", "text/plain; charset=utf-8");
            return;
        }
        Path file = WEB_ROOT.resolve(filename).normalize();
        if (!file.startsWith(WEB_ROOT) || !Files.isRegularFile(file)) {
            sendText(exchange, 404, "Not found.", "text/plain; charset=utf-8");
            return;
        }
        byte[] nonceBytes = new byte[18];
        RANDOM.nextBytes(nonceBytes);
        String nonce = Base64.getEncoder().encodeToString(nonceBytes);
        String page = Files.readString(file, StandardCharsets.UTF_8).replace("__CSP_NONCE__", nonce);
        exchange.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; style-src 'self' 'nonce-" + nonce
                        + "'; script-src 'self' 'nonce-" + nonce
                        + "'; img-src 'self' data:; connect-src 'self'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'");
        sendText(exchange, 200, page, "text/html; charset=utf-8");
    }

    private static void addSecurityHeaders(Headers headers) {
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Content-Security-Policy", "default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:; connect-src 'self'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'");
        headers.set("Cache-Control", "no-store");
    }

    private static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        sendText(exchange, status, Json.stringify(value), "application/json; charset=utf-8");
    }

    private static void sendText(HttpExchange exchange, int status, String value, String contentType) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    private static final class State implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private final ArrayList<User> users = new ArrayList<>();
        private final ArrayList<Student> students = new ArrayList<>();
        private final ArrayList<Fee> fees = new ArrayList<>();
        private final ArrayList<Payment> payments = new ArrayList<>();
    }

    private static final class User implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private String username;
        private final String role;
        private final String studentId;
        private String passwordHash;
        private String name;
        private String email;
        private String phone;

        private User(String username, String role, String studentId, String passwordHash) {
            this(username, role, studentId, passwordHash, null, null, null);
        }

        private User(String username, String role, String studentId, String passwordHash,
                     String name, String email, String phone) {
            this.username = username;
            this.role = role;
            this.studentId = studentId;
            this.passwordHash = passwordHash;
            this.name = name;
            this.email = email;
            this.phone = phone;
        }
    }

    private static final class Student implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private final String id;
        private String name;
        private final String course;
        private final int year;
        private final String section;
        private String email;
        private String phone;

        private Student(String id, String name, String course, int year, String section, String email, String phone) {
            this.id = id;
            this.name = name;
            this.course = course;
            this.year = year;
            this.section = section;
            this.email = email;
            this.phone = phone;
        }
    }

    private static final class Fee implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private final String id;
        private final String studentId;
        private final String category;
        private final String course;
        private final int year;
        private final long totalCents;
        private final String dueDate;
        private final String createdAt;
        private long paidCents;

        private Fee(String id, String studentId, String category, String course, int year, long totalCents,
                    String dueDate, String createdAt) {
            this.id = id;
            this.studentId = studentId;
            this.category = category;
            this.course = course;
            this.year = year;
            this.totalCents = totalCents;
            this.dueDate = dueDate;
            this.createdAt = createdAt;
        }
    }

    private static final class Payment implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private final String id;
        private final String feeId;
        private final String studentId;
        private final long amountCents;
        private final String mode;
        private final String reference;
        private final String date;
        private final String receiptId;

        private Payment(String id, String feeId, String studentId, long amountCents, String mode, String reference,
                        String date, String receiptId) {
            this.id = id;
            this.feeId = feeId;
            this.studentId = studentId;
            this.amountCents = amountCents;
            this.mode = mode;
            this.reference = reference;
            this.date = date;
            this.receiptId = receiptId;
        }
    }

    private static final class LoginSession {
        private String username;
        private final String role;
        private final String studentId;
        private final long expiresAt;

        private LoginSession(String username, String role, String studentId, long expiresAt) {
            this.username = username;
            this.role = role;
            this.studentId = studentId;
            this.expiresAt = expiresAt;
        }
    }

    private static final class ApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        private ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static final class Json {
        private Json() {
        }

        private static String stringify(Object value) {
            if (value == null) {
                return "null";
            }
            if (value instanceof String text) {
                return quote(text);
            }
            if (value instanceof Number || value instanceof Boolean) {
                return value.toString();
            }
            if (value instanceof Map<?, ?> object) {
                List<String> entries = new ArrayList<>();
                object.forEach((key, item) -> entries.add(quote(key.toString()) + ":" + stringify(item)));
                return "{" + String.join(",", entries) + "}";
            }
            if (value instanceof Iterable<?> array) {
                List<String> items = new ArrayList<>();
                array.forEach(item -> items.add(stringify(item)));
                return "[" + String.join(",", items) + "]";
            }
            throw new IllegalArgumentException("Unsupported JSON value.");
        }

        private static String quote(String text) {
            StringBuilder output = new StringBuilder("\"");
            for (int i = 0; i < text.length(); i++) {
                char character = text.charAt(i);
                switch (character) {
                    case '"' -> output.append("\\\"");
                    case '\\' -> output.append("\\\\");
                    case '\b' -> output.append("\\b");
                    case '\f' -> output.append("\\f");
                    case '\n' -> output.append("\\n");
                    case '\r' -> output.append("\\r");
                    case '\t' -> output.append("\\t");
                    default -> {
                        if (character < 0x20) {
                            output.append(String.format("\\u%04x", (int) character));
                        } else {
                            output.append(character);
                        }
                    }
                }
            }
            return output.append('"').toString();
        }
    }
}
