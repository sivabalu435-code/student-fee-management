# FeeFlow API Reference

FeeFlow exposes its API from the Java HTTP server at `/api/*`. Successful
responses use JSON. Except for login and logout, requests require the bearer
token returned by login:

```http
Authorization: Bearer <token>
```

The current frontend sends request parameters as URL-encoded form data. GET
filters are supplied in the query string.

## Endpoints

| Method | Path | Access | Purpose |
| --- | --- | --- | --- |
| `POST` | `/api/login` | Public | Sign in with username, password, and account role. Returns a session token and account details. |
| `POST` | `/api/logout` | Public; token is used when present | End the session associated with the supplied bearer token. |
| `GET` | `/api/me` | Authenticated | Return the current account identity and role. |
| `GET` | `/api/profile` | Authenticated | Get the current user's profile. |
| `POST` | `/api/profile` | Authenticated | Update the current user's profile. |
| `POST` | `/api/change-password` | Authenticated | Change the current user's password. |
| `GET` | `/api/dashboard` | Authenticated | Return dashboard data for the current role. |
| `GET` | `/api/students` | Admin, staff | List or search students; optional search query: `q`. |
| `POST` | `/api/students` | Admin, staff | Add a student. |
| `POST` | `/api/students/credentials` | Admin, staff | Update a student's account credentials. |
| `GET` | `/api/staff` | Admin | List staff accounts. |
| `POST` | `/api/staff` | Admin | Add a staff account. |
| `GET` | `/api/fees` | Authenticated | List fees visible to the current user. |
| `POST` | `/api/fees` | Admin, staff | Create a fee structure. |
| `GET` | `/api/payments` | Authenticated | List payments visible to the current user. |
| `POST` | `/api/payments` | Admin, staff | Record a payment. |
| `GET` | `/api/reports` | Admin, staff | Return fee and payment reporting data. |

Roles are `ADMIN`, `STAFF`, and `STUDENT`. Protected endpoints return `401`
when the request is unauthenticated and `403` when the account lacks the
required role. Unknown API routes return `404`; invalid request data may return
`400`.

For required fields and validation rules, refer to the corresponding handler in
[`backend/Main.java`](../backend/Main.java). This reference describes the
endpoints implemented in the current source, not a separately deployed service.
