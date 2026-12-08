# FeeFlow — Student Fee Management System

A lightweight student fee-management web app built with Java and plain HTML, CSS, and JavaScript. It uses only the JDK: no database server, framework, or package manager is required. Application data is stored locally in `data/fee-data.bin`.

## Project folders

- `frontend/index.html` contains the complete browser interface, including its CSS and JavaScript.
- `backend/Main.java` contains the Java HTTP server and application logic.
- `docs/api-reference.md` documents the HTTP API implemented by the backend.
- `data/` stores local application data and is excluded from version control.
- `build/` contains generated Java classes and is excluded from version control.

## PBL submission materials

The application source code is organized in `backend/` and `frontend/`; no separate
code-snippet copy is needed. The implemented API is documented in
[docs/api-reference.md](docs/api-reference.md).

Add the final, team-approved project report as `docs/project-report.pdf` and the
presentation as `presentation/project-presentation.pptx` before submitting the
public repository link. Do not add student records, real credentials, or other
private data.

## Run on Windows

1. Install JDK 17 or later and make sure `java` and `javac` are available in PowerShell.
2. Before the first launch, set unique initial passwords of 8–128 characters in
   the local environment variables `FEEFLOW_ADMIN_PASSWORD`,
   `FEEFLOW_STAFF_PASSWORD`, and `FEEFLOW_STUDENT_PASSWORD`. Do not commit these
   values. They are used only when the initial local data file is created.
3. From the project folder, run `run.bat`.
4. Open [http://localhost:8080](http://localhost:8080).

To use another port, set the `PORT` environment variable before launching:

```powershell
$env:PORT = "8081"
.\run.bat
```

## Access from another device on your Wi-Fi

1. On the host computer, run `run-lan.bat` to start the app listening on network interfaces:

2. Run `ipconfig` on that computer and find its IPv4 address on the active Wi-Fi network.
3. On the other device, open `http://<host-ipv4>:8080` (replace `<host-ipv4>` with that address).
4. If Windows Firewall prompts, allow Java only on a trusted **Private** network. Keep both devices on the same trusted network.
5. If another device still cannot connect, run this in an **Administrator PowerShell** window to allow only private-network connections:

   ```powershell
   New-NetFirewallRule -DisplayName "FeeFlow LAN access" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 8080 -Profile Private
   ```

The default `run.bat` setting binds only to localhost. LAN mode uses plain HTTP and locally configured credentials, so use it only for testing on a trusted network. Do not forward the port from a router or expose this demo directly to the public internet.

Initial account usernames:

| Role | Username | Initial password environment variable |
| --- | --- | --- |
| Administrator | `admin` | `FEEFLOW_ADMIN_PASSWORD` |
| Accounts staff | `accounts` | `FEEFLOW_STAFF_PASSWORD` |
| Student | `student` | `FEEFLOW_STUDENT_PASSWORD` |

The seed data uses fictional sample students and reserved `.invalid` email addresses. Public internet access requires a production deployment with HTTPS, production authentication, and a secure database; this local demo does not provide those protections.

## Features

- Role-aware sign-in for administrators, accounts staff, and students.
- Administrator- and staff-created student profiles. Each student account is saved as both a user and student record; existing fee categories for the selected course and year are assigned automatically.
- Fee records by course, year, and category.
- Payment recording with amount validation and duplicate-reference checks.
- Printable payment receipts, payment history, pending and overdue tracking.
- Collection summaries and fee-category reports.
- Persistent local data with atomic file replacement and password hashing.

The initial demo data is created the first time the application runs. To reset it, stop the server and remove `data/fee-data.bin`; the next launch will create fresh sample data.
