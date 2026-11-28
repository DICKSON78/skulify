# Skulify — Module Reference

This document describes the fee, pocket-money, store, retail, library, lab, school-operations, academic-automation, parent-portal, and online-testing modules added on top of the existing generic CRUD platform.

## Design principles

- The generic `CrudService` / `CrudController` and `/api/v1/{resource}` routes are unchanged in shape. New entities are registered in `CrudService.TYPES` and get index/create/edit pages automatically from `RESOURCE_CONFIGS`.
- Domain actions that need invariants (top-ups, POS charges, fee payments, loans, approvals) live in dedicated services and controllers alongside CRUD. They are **not** implemented as generic ledger writes.
- `ResourceAccessPolicy` is the single source of truth for role permissions. Row scope for parents/students comes from `StudentLinked` entities, `CrudService`, and `OperationsSupport.requireVisibleStudent()`.
- A card is technology-agnostic: `PocketCard.cardUid` can hold an NFC, RFID, or QR identifier. `StoreTerminal.code` is recorded on each purchase for audit.
- All money movements are immutable ledger rows. Header balances are derived and updated in the same transaction.
- Date/time text fields use `TimeValues` (whole-second ISO-8601 UTC) so values fit the existing `VARCHAR(20)` schema and remain lexicographically sortable.

## Roles added

| Role | Owns | Main permissions |
| --- | --- | --- |
| `LIBRARIAN` | Books, copies, loans, reservations, lab sessions | Full library/lab CRUD and actions; read students, teachers, classes, subjects, timetable, departments, tasks, store items |
| `STORE_KEEPER` | Store items, terminals, inventory, stock, purchase requests | Full store CRUD, stock movements, purchase approvals/receiving, read/update work queue |
| `CASHIER` | POS and top-ups | `store-pos`, `pocket-topups`; read cards, transactions, store items/terminals, fees, invoices, tasks |

Existing roles keep their previous access. Parents/students gain read access to their child's cards, limits, transactions, library records, and lab sessions, plus the guarded actions listed below.

## Generic resources registered

All are available under `/api/v1/{resource}` with the standard index/create/edit UI:

| Group | Resources |
| --- | --- |
| Fees | `fee-categories`, `fee-plans`, `invoices`, `invoice-items` |
| Pocket money | `pocket-cards`, `spending-limits`, `pocket-transactions` |
| Store | `store-items`, `store-terminals`, `inventory-items`, `stock-movements`, `purchase-requests` |
| Operations | `departments`, `staff-attendance`, `school-tasks`, `staff-leaves`, `school-events` |
| Library/lab | `books`, `book-copies`, `book-loans`, `book-reservations`, `lab-sessions` |
| Academic planning | `periods`, `exams`, `exam-sessions`, `duty-assignments`, `report-cards`, `parent-letters` |

`pocket-topups`, `store-pos`, `marks-upload`, `timetable-generate`, `duty-generate`, `exam-schedule`, `results-generate`, `results-submissions`, `results-arrange`, `results-approve`, `academic-automation`, `online-tests`, and `test-attempts` are **policy-only pseudo-resources**. They have no CRUD table or route; they gate the domain endpoints below. `OnlineTest` rows are managed through `/api/v1/tests`. `ReportCard` and `ParentLetter` implement `StudentLinked`, so guardians and students only ever see their own child's **published** results.

## Fee management

### Lifecycle

1. Define a `FeeCategory` and a `FeePlan` (amount, class, term, due date, frequency).
2. Issue an invoice with `POST /api/v1/fee-management/invoices`.
   - Creates `Invoice` + `InvoiceItem`.
   - Creates a `FeeRecord` with `reference = invoiceNo`, so the existing fee ledger and reports keep working.
   - Sends an in-app/SMS guardian notification to the outbox.
   - `POST /api/v1/fee-management/invoices/generate` issues invoices for every active student in a class from one plan.
3. Record payment with `POST /api/v1/fee-management/fees/{feeId}/payments`.
   - `FeeService` writes a separate `FeePayment` and recomputes `FeeRecord.paidAmount`/`status`.
   - `FeeManagementService` mirrors the same totals and status onto the linked `Invoice`.
   - Statuses: `PENDING` → `PARTIAL` → `PAID`.
4. Reverse with `POST /api/v1/fee-management/payments/{id}/reverse`. Only `CONFIRMED` payments can be reversed; fee, invoice, and payment statuses are restored consistently.
5. `GET /api/v1/fee-management/summary` returns billed, collected, and outstanding totals for scoped data.

Guardians may read invoices/plans/categories and fee records for their own child, but cannot issue or reverse invoices. Accountants and admins own the write actions.

### API

| Method | Path | Permission |
| --- | --- | --- |
| `POST` | `/api/v1/fee-management/invoices` | `invoices:CREATE` |
| `POST` | `/api/v1/fee-management/invoices/generate` | `invoices:CREATE` |
| `POST` | `/api/v1/fee-management/fees/{id}/payments` | `fees:UPDATE` |
| `POST` | `/api/v1/fee-management/payments/{id}/reverse` | `payments:UPDATE` |
| `GET` | `/api/v1/fee-management/summary` | `fees:READ` |

## Pocket money and school store POS

### Card and top-up flow

1. An admin/accountant/cashier issues a `PocketCard` with a `cardUid`. The card starts `ACTIVE` with configurable daily/weekly/monthly limits.
2. A parent tops up with `POST /api/v1/pocket/cards/{id}/topups`.
   - `amount` must be positive.
   - `providerReference` (e.g. M-PESA code) is idempotent: replaying the same reference returns the original transaction.
   - A `TOPUP` ledger row is written and `card.balance` increases in the same transaction.
3. The parent sets limits with `PUT /api/v1/pocket/cards/{id}/limits`.
   - Empty `category` updates card-level daily/weekly/monthly limits.
   - A `category` updates that category's daily/weekly limits.
   - `POST /api/v1/pocket/cards/{id}/status` freezes, marks lost, or closes a card.
4. `GET /api/v1/pocket/cards/{id}/balance` returns the balance, current limits, and spent today/week/month. `GET .../transactions` returns the ledger.

### Checkout flow

`POST /api/v1/store/pos/charge` accepts:

```json
{
  "cardUid": "CARD-ABCD1234",
  "terminalCode": "POS-01",
  "storeItemId": "<uuid>",
  "quantity": 2,
  "providerReference": "SALE-0001"
}
```

The service checks, in one transaction:

- card is `ACTIVE`;
- terminal exists and is `ACTIVE` (optional for manual sales, but recorded when present);
- item is active and has enough stock;
- balance covers `price × quantity`;
- card daily/weekly/monthly and category daily/weekly limits are not exceeded;
- `providerReference` is not a replay.

On success it writes a `PURCHASE` ledger row with `balanceAfter`, debits the card, decrements store stock, stamps `terminal.lastSeenAt`, audits the sale, and notifies the guardian when the remaining balance drops to 20% of the daily limit.

`POST /api/v1/store/transactions/{id}/refund` reverses a posted purchase, credits the card, restores stock, and writes a `REFUND` row.

### API

| Method | Path | Permission |
| --- | --- | --- |
| `POST` | `/api/v1/pocket/cards` | `pocket-cards:CREATE` |
| `GET` | `/api/v1/pocket/cards/{id}/balance` | `pocket-cards:READ` |
| `POST` | `/api/v1/pocket/cards/{id}/topups` | `pocket-topups:CREATE` |
| `PUT` | `/api/v1/pocket/cards/{id}/limits` | `spending-limits:UPDATE` |
| `POST` | `/api/v1/pocket/cards/{id}/status` | `pocket-cards:UPDATE` |
| `GET` | `/api/v1/pocket/cards/{id}/transactions` | `pocket-transactions:READ` |
| `POST` | `/api/v1/store/pos/charge` | `store-pos:CREATE` |
| `POST` | `/api/v1/store/transactions/{id}/refund` | `store-pos:UPDATE` |

Common 409 conflicts: `INSUFFICIENT_BALANCE`, `SPENDING_LIMIT_EXCEEDED`, `OUT_OF_STOCK`. Common 400 errors: `CARD_NOT_ACTIVE`, `TERMINAL_INACTIVE`, `ITEM_INACTIVE`, `INVALID_QUANTITY`.

### Ledger-backed Pocket Money

The `/api/v1/pocket-money/...` module stores money in append-only `pm_*` tables. Corrections are reversing postings, never edits; the cached wallet balance is updated in the same transaction as its ledger entries; reconciliation jobs persist in-app alerts on mismatches; every write and webhook is idempotent; and balances may never go negative. Double-entry postings always balance. `POST /api/v1/pocket-money/ledger/reversals` posts equal-and-opposite `REVERSAL` rows linked by `reversal_of` and requires an `Idempotency-Key`; it never mutates the original entries.

Per-school policy lives in `pm_schools` (`topup_fee_percent`, `offline_cap`, `refund_window_minutes`, `daily_cash_limit`, `currency`) and falls back to `skulify.pocket-money.*` properties. School administrators can read/update it through `GET`/`PUT /api/v1/pocket-money/schools/{tenantId}/settings`; `PUT` requires an `Idempotency-Key`, and superadmins must select a real school with `X-Tenant-Id` (the system tenant and path/header mismatch are rejected). Fee and limit changes never alter idempotency fingerprints for existing commands.

Spending controls are enforced inside the locked wallet transaction: per-transaction/period limits, blocked categories, category daily/weekly/monthly caps (`pm_spending_category_limits`, V14), PIN threshold with hashed `pin_hash` and lockout, and the school offline cap. Purchase commands accept optional `category` and `pin`; retail checkout passes the product category (or `MIXED` for a multi-category basket). Card UIDs and device keys are stored only as SHA-256 hashes; `uid_label` is a masked, non-reversible label derived from that hash and exposed as `uidLabel`/`uid` for display only. POS/tap inputs always require the real UID typed or scanned by the user.

Inbound provider callbacks use `POST /api/v1/pocket-money/webhooks/{provider}` with `X-Tenant-Id`, `X-Provider-Event-Id`, and `X-Skulify-Signature: sha256=<HMAC>`; the shared secret comes from `skulify.pocket-money.webhook-secret`. Verified callbacks are stored immutably in `pm_webhook_events`; replaying the same tenant/provider/event returns the stored response, and reusing an event id with a different payload conflicts. The legacy `/api/v1/store/pos/charge` and `/api/v1/store/transactions/{id}/refund` endpoints now also require `Idempotency-Key` and route through the same append-only ledger, with cached balances updated in the same transaction. Document uploads require `Idempotency-Key` as well.

Cash requests may also be created and confirmed by `CASHIER`, `STORE_KEEPER`, `ACCOUNTANT`, `REGISTRAR`, and `HR_MANAGER` staff. Guardian approval, payout reference, and teacher/staff confirmation of agent withdrawal remain unchanged, and the legacy cash-out path is the only debit route for that workflow.

## Library and computer lab

1. Maintain `Book` catalogue rows with total/available copies and optional `digitalUrl`; register barcoded `BookCopy` rows.
2. `POST /api/v1/library/loans` checks out an available copy to a student:
   - maximum 5 active loans (`BORROWED` or `OVERDUE`);
   - overdue fines must be cleared first;
   - loan period is 14 days; copy status and book availability are updated atomically.
3. `POST /api/v1/library/loans/{id}/return` calculates a 500 TZS/day overdue fine, restores the copy, and increments availability.
4. `POST /api/v1/library/loans/{id}/renew` adds 7 days, but is blocked when an active reservation exists.
5. `POST /api/v1/library/reservations` places a hold for a student.
6. `POST /api/v1/library/lab-sessions` books lab time. It rejects seat/student overlaps, requires a lab name and valid time range, and requires the selected book to have a digital copy when one is supplied. The session record carries the book reference, giving the student digital library access during study time.
7. `GET /api/v1/library/summary` returns title, loan, active-loan, and lab-session counts.

Librarians own catalogue and circulation. Teachers can read library records and book lab sessions. Parents/students can read their own records and create reservations/lab bookings; `requireVisibleStudent()` prevents acting for another child.

Common 409 conflicts: `COPY_NOT_AVAILABLE`, `LOAN_LIMIT`, `OUTSTANDING_FINE`, `BOOK_RESERVED`, `LAB_CONFLICT`.

## School operations (beyond students)

| Area | What is covered |
| --- | --- |
| Departments | `departments` with head teacher, budget, status; `POST /api/v1/operations/departments/{id}/head` assigns a head |
| Staff attendance | `staff-attendance` for teacher/staff check-in, check-out, status, and remarks |
| Work queue | `school-tasks` for automated and manual jobs, with priority, due date, department, completion timestamp; `POST /api/v1/operations/tasks/{id}/complete` |
| Inventory | `inventory-items` plus `stock-movements` (`IN`, `OUT`, `ADJUST`) through `POST /api/v1/operations/stock/movements` |
| Purchasing | `purchase-requests` with approve/reject and receiving through `POST /api/v1/operations/purchase-requests/{id}/approve` and `/receive` |
| Notifications | `GET /api/v1/operations/notifications` lists pending outbox messages; dispatch is automated |

Low stock (`quantity <= reorderLevel`) automatically creates a pending purchase request and a high-priority review task, and never duplicates an open request for the same item. Approving or rejecting a request also creates a follow-up task. Receiving an approved request posts an `IN` stock movement.

`GET /api/v1/operations/summary` is the data source for the Operations Hub page.

## Academic automation

`AcademicAutomationService` turns the flat academic records into real school workflows. All actions are guarded by `ResourceAccessPolicy` and write an audit entry.

### Timetable generation

`POST /api/v1/academics/timetable/generate` builds a weekly timetable for one class from `Period` time slots, active `Subject` rows, and `TeacherAssignment` rows. It assigns a teacher per subject, falls back to the class teacher, and calls the existing clash checks so a class, teacher, or room is never double-booked. Conflicting slots are skipped and reported, never overwritten. Set `replace=true` to clear the class's existing entries first. Defaults: all active periods, all weekdays, and the school class's room.

### Bulk marks upload

`POST /api/v1/academics/marks/bulk` upserts `GradeRecord` rows for a whole class from an `entries` array of `{ studentId, score, remarks }`. It requires the caller to be assigned to the subject (admins/registrars bypass this via `isPrivileged()`), rejects students not actively enrolled in the class, validates `0 <= score <= maxScore`, and computes the grade band with `GradingService`. Set `notify=true` to queue a guardian message per student.

### Spreadsheet marks upload

The clerk-friendly spreadsheet flow is an Excel-compatible UTF-8 CSV:

1. `GET /api/v1/academics/marks/template?classId=...&examType=TEST&term=TERM%201` downloads a template prefilled with the active class register (registration number, student name and score column).
2. Fill the `score` column and upload the file as multipart `file` to `POST /api/v1/academics/marks/import`, together with `classId`, `subjectId`, `examType`, `term`, `maxScore`, `notify`, and `autoResults` (default `false`).
3. `ResultsAutomationService` parses the CSV into `GradeRecord` rows and grades them through `GradingService`. When `autoResults=true` it only prepares a reusable `Exam` and **draft** `ReportCard` rows; it never ranks, publishes, or generates letters.

`POST /api/v1/academics/results/letters/generate` generates parent letters **only from published** report cards. Each letter records the student's strongest and weakest subjects, the class position, and a next-semester requirements section derived from weak subjects and average. The import response reports saved marks and how many draft cards were prepared for the class teacher.

### Duty roster and staff leave

- `POST /api/v1/academics/duty/generate` rotates active teachers across duty types (default `ASSEMBLY, DISCIPLINE, LUNCH, DISMISSAL`) for a date range, excluding teachers on approved leave and skipping duplicate assignments.
- `POST /api/v1/academics/duty/{id}/cancel` marks a duty `CANCELLED`.
- `POST /api/v1/academics/leaves/{id}/decision` approves or rejects a `StaffLeave`. Approval stamps the decision, notifies the teacher, and opens a high-priority `school-tasks` item to arrange duty cover.

### Exam scheduling and results

- `POST /api/v1/academics/exams/{id}/schedule` places each class/subject paper into a clash-free date and time slot, sets an invigilator from teacher assignments, and moves the exam to `SCHEDULED`.
- `POST /api/v1/academics/results/generate` prepares ranked `ReportCard` rows from grades matching the exam's type and term: total, maximum, average, grade, position, and class size. Re-running prepares drafts in place (references stay stable).

#### Class-teacher approval workflow

Each result card follows `DRAFT → ARRANGED → SENT_TO_ACADEMIC → PUBLISHED`. No scheduled job can cross these gates.

| Endpoint | Role gate | Effect |
| --- | --- | --- |
| `GET /api/v1/academics/results/context?classId=...&examType=...&term=...` | `results-submissions:READ` (teacher, class teacher, academic, admin) | Scoped classes, subjects, exams, students, uploaded marks, submission summaries and current cards. Class teachers only see their assigned classes; academic/admin see all. |
| `POST /api/v1/academics/results/arrange` | `results-arrange:CREATE` (class teacher or admin) | Recalculates every uploaded subject mark into total, average, grade, `position`, `classSize`, and sets cards to `ARRANGED`. Published classes cannot be recalculated. |
| `POST /api/v1/academics/results/approve` | `results-approve:CREATE` (class teacher or admin) | Requires an arranged class; moves all cards to `SENT_TO_ACADEMIC` and notifies `ACADEMIC_MASTER`. |
| `POST /api/v1/academics/results/publish` | `report-cards:UPDATE` (academic master or admin) | Publishes all `SENT_TO_ACADEMIC` cards for the exam (optionally one class) and notifies guardians. |
| `POST /api/v1/academics/results/{id}/publish` | academic master or admin | Publishes one approved card; rejects drafts and arranged cards with `NOT_APPROVED`. |

`GET /api/v1/academics/summary` now exposes `draftResults`, `arrangedResults`, `awaitingPublication`, and `publishedResults` alongside the existing counts. Published cards cannot be rearranged or sent again.

### Daily automation

`POST /api/v1/academics/automation/daily` sends tomorrow's duty and exam reminders, escalates overdue work tasks to `URGENT`, and prepares the staff roll call. It is idempotent: repeated runs do not duplicate attendance rows. Result publication is deliberately **not** part of this job — it always requires class-teacher approval and an academic decision.

### Parent portal

`GET /api/v1/parent-portal/children` lists students linked to the logged-in guardian (`Student.guardianUserId` / `Student.userId`). `GET /api/v1/parent-portal/overview?studentId=...` returns one authorised aggregate with every linked record: subject results grouped by term, attendance summary and raw records, **published-only** report cards and class positions, generated parent letters, fee totals, invoices and per-payment `feeContributions` with `contributionStatus` (`PAID`/`PARTIAL`/`UNPAID`), the class timetable, and enrolments. Draft, arranged, and sent-to-academic cards are filtered out in `ParentPortalService`, `CrudService` list queries, and per-record access checks, so a guessed card id or stale payload cannot reveal an unapproved position. The `/parent-portal` page keeps summary metrics only on **Overview**, exposes the child selector on every tab, shows fee contributions in the Fees tab, labels the position tile `Published class position`, and derives attendance from the selected child's semester/class progress.

### Online tests

`POST /api/v1/tests` lets a teacher prepare a test (title, class, subject, duration, optional teacher code, and questions with options, correct index and points). A six-digit code is generated when none is supplied. `GET /api/v1/tests` lists tests prepared by the teacher (admins see all), `GET /api/v1/tests/{id}/link` returns the signed student link, and `POST /api/v1/tests/{id}/publish` / `/close` (or `POST /api/v1/tests/{id}/status` with `status`) change the status. Links are JWT `TEST_LINK` tokens carrying tenant and test identifiers; `/test/{token}` is a public SPA route and the public API restores tenant scope with `TenantContext.callAs(...)`.

Students enter the teacher code and their registration number (`Student.studentCode`). `GET /api/v1/public/tests/{token}/preview?accessCode=...`, `POST .../start`, and `POST .../submit` validate the code, the test's published status, the class enrolment, and the timer. Attempts are stored per `testId + studentId`, so a resubmission updates the same row. `GET /api/v1/tests/{id}/results` lists every active enrolment with attended/not-attended, score, and submission time, plus totals and average score.

### API

| Method | Path | Permission |
| --- | --- | --- |
| `POST` | `/api/v1/academics/timetable/generate` | `timetable:CREATE` |
| `POST` | `/api/v1/academics/marks/bulk` | `marks-upload:CREATE` + subject assignment |
| `GET` | `/api/v1/academics/marks/template` | `marks-upload:CREATE` |
| `POST` | `/api/v1/academics/marks/import` | `marks-upload:CREATE` + subject assignment |
| `POST` | `/api/v1/academics/results/letters/generate` | `results-generate:CREATE` |
| `POST` | `/api/v1/academics/duty/generate` | `duty-assignments:CREATE` |
| `POST` | `/api/v1/academics/duty/{id}/cancel` | `duty-assignments:UPDATE` |
| `POST` | `/api/v1/academics/leaves/{id}/decision` | `staff-leaves:UPDATE` |
| `POST` | `/api/v1/academics/exams/{id}/schedule` | `exam-sessions:CREATE` |
| `POST` | `/api/v1/academics/results/generate` | `report-cards:CREATE` |
| `POST` | `/api/v1/academics/results/{id}/publish` | `report-cards:UPDATE` |
| `GET` | `/api/v1/academics/summary` | `exams:READ` |
| `POST` | `/api/v1/academics/automation/daily` | `academic-automation:CREATE` |
| `GET` | `/api/v1/parent-portal/children` | `students:READ` + guardian row scope |
| `GET` | `/api/v1/parent-portal/overview` | `students:READ` + guardian row scope |
| `POST` | `/api/v1/tests` | `online-tests:CREATE` |
| `GET` | `/api/v1/tests` | `online-tests:READ` |
| `GET` | `/api/v1/tests/{id}/link` | `online-tests:READ` |
| `POST` | `/api/v1/tests/{id}/publish`, `/close`, `/status` | `online-tests:UPDATE` |
| `GET` | `/api/v1/tests/{id}/results` | `online-tests:READ` |
| `GET` | `/api/v1/public/tests/{token}/preview` | Signed `TEST_LINK` token + code |
| `POST` | `/api/v1/public/tests/{token}/start`, `/submit` | Signed `TEST_LINK` token + code |

Admins and registrars own planning and result actions; teachers may upload marks for their assigned subjects, prepare and run their own tests, and read duty/report data. Attempts and parent letters are read-only for teachers. Guardians and students can read their own report cards and letters through `/api/v1/report-cards` and `/api/v1/parent-letters`, or the aggregate parent portal API. Public test endpoints are the only anonymous domain routes; they accept a short-lived signed link and no stored credentials.

## Frontend pages

| Route | Page | Purpose |
| --- | --- | --- |
| `/pocket-money` | `PocketMoney.tsx` | Select child card, top up, set limits, view ledger |
| `/library-desk` | `LibraryDesk.tsx` | Issue/return/renew books, reserve, book lab time |
| `/store-pos` | `RetailStorePos.tsx` | Camera/manual barcode scan, `/` and `F2` shortcuts, active discount picker, stock/expiry basket warnings, card checkout, and 80 mm receipt with print/preview/download/return |
| `/operations-hub` | `OperationsHub.tsx` | Summary, quick links, approve requests, complete tasks |
| `/timetable-generator` | `TimetableGenerator.tsx` | Choose class, days, and periods; generate a clash-free timetable |
| `/marks-upload` | `MarksUpload.tsx` | Five tabs — Marks entry, Review submissions, Class positions, Spreadsheet import, Grade history. Tables use the shared `re-table` shell with value-aware icons and centred empty states. |
| `/duty-roster` | `DutyRoster.tsx` | Generate teacher duty rotations, cancel duties, decide leave requests |
| `/results-planning` | `ResultsPlanning.tsx` | Schedule exam papers, prepare drafts, publish class-teacher-approved results, run daily jobs |
| `/parent-portal` | `ParentPortal.tsx` | All linked child data in tabs: results by term, attendance, cards, letters, fees, timetable |
| `/online-tests` | `OnlineTests.tsx` | Prepare/publish tests, copy student links, view attendance and scores |
| `/test/:token` | `TakeTest.tsx` | Public student test page: teacher code + registration number, timed questions, submission |
| `/parent-letters` | `ResourcePage` | Index/create/edit page for automatically generated guardian letters |

The retail screens share a two-column workbench. Barcode scanning uses the browser `BarcodeDetector` when available and always keeps a manual SKU/barcode fallback. Expiry chips use 7/30/90-day tiers, reorder suggestions link into `/purchase-requests?productId=...&quantity=...`, and purchase orders have a status filter plus a flat detail modal. All money remains server-authoritative; the UI warnings never bypass stock, expiry, balance, or idempotency checks.

All other resources use the existing MTAI-style index cards/tables and create/edit pages. Custom pages reuse the same navy sidebar, palette, and shared CSS classes; no gradients were introduced. Sidebar group names are static section headers; every accessible module link is always visible underneath them, with no collapse state that can hide a module.

The PWA is a hand-written app shell: `manifest.json` and `sw.js` live in both `public/` and the packaged `static/` directory. The cache is `skulify-v20`; it precaches only shell assets and bypasses `/api/` and `/actuator/` so tenant data is never served from the service worker.

## Automation

Background jobs are opt-in and disabled by default. Enable with `AUTOMATION_ENABLED=true`. Each job runs once per tenant inside `TenantContext.runAs(...)`, so tenant isolation and auditing stay correct outside HTTP requests.

| Job | Default schedule | Env override | Action |
| --- | --- | --- | --- |
| Fee reminders | `0 0 6 * * *` (UTC) | `AUTOMATION_FEE_CRON` | Flags overdue invoices/fees and queues guardian reminders |
| Library expiry | `0 5 6 * * *` (UTC) | `AUTOMATION_LIBRARY_CRON` | Marks loans overdue and computes daily fines |
| Stock reorder | `0 10 6 * * *` (UTC) | `AUTOMATION_REORDER_CRON` | Creates purchase requests and high-priority tasks for low stock |
| Result publishing | `0 15 6 * * *` (UTC) | `AUTOMATION_RESULT_CRON` | Retained for schedule compatibility; publishes nothing until a class teacher arranges/approves and academic publishes explicitly |
| Academic reminders | `0 20 6 * * *` (UTC) | `AUTOMATION_DUTY_CRON` | Sends tomorrow's duty and exam reminders to teachers/guardians |
| Daily school run | `0 25 6 * * *` (UTC) | `AUTOMATION_DAILY_CRON` | Sends reminders, escalates tasks, prepares staff roll call; never publishes results |
| Notification dispatch | every 15 min | `AUTOMATION_DISPATCH_MS` | Drains the outbox through the configured adapter, marking rows `SENT`/`FAILED` |

`NotificationService.deliver()` currently logs each message. Replace that method with SMS/email/WhatsApp gateway calls when credentials are available; retries remain auditable because outbox rows are never deleted.

## Runbooks

### Verify a production deployment

```bash
docker compose up -d --build
curl -fsS http://localhost:8085/actuator/health
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8085/api/v1/students          # 401
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8085/v3/api-docs              # 404
docker compose exec -T postgres psql -U school_wallet -d school_wallet \
  -c "select version, description, success from flyway_schema_history order by installed_rank;"
```

Expected migrations: `1 foundation`, `1.1 school core`, `2 school workflows`, `3 operations`, `4 academic automation`, `5 parent portal testing`, `6 student location and rebrand`, `7 roles positions documents`, `8 cash withdrawal requests`, `9 pocket money init`, `10 student prefect roles`, `11 term attendance weeks`, `12 pocket money card labels`, `13 retail engine`, `14 pocket money policy`, `15 pocket money integrity`, all successful. For a production-style check, `BOOTSTRAP_ENABLED=false` leaves `app_users` at zero; the local always-on stack seeds 12 demo users instead.

### Reconcile a card

```sql
select sum(amount) filter (where type = 'TOPUP') as topups,
       sum(amount) filter (where type = 'PURCHASE') as spent,
       max(balance_after) filter (where status = 'POSTED') as ledger_balance
from pocket_transactions
where tenant_id = :tenantId and card_id = :cardId;

select balance from pocket_cards where tenant_id = :tenantId and id = :cardId;
```

`ledger_balance` and `pocket_cards.balance` must agree. Reversed rows stay in the ledger with `status = 'REVERSED'` and are excluded from spend totals.

### Reconcile a fee

`FeeRecord.reference` equals `Invoice.invoiceNo`. Compare `fee_records.paid_amount` with `invoices.paid_amount`; both are updated by the same payment service call. Payment reversals restore both totals.

### Investigate failed automation

1. Check the application log for `Automation job failed for tenant`.
2. Inspect the tenant's `notification_outbox` rows with `status = 'FAILED'` and `last_error`.
3. Verify cron properties and that `AUTOMATION_ENABLED=true` reached the container.
4. Re-run the specific service action manually through its API once the root cause is resolved.

## Retail engine (V13)

Migration `V13__retail_engine.sql` adds retail suppliers, batches, stock movements, sales/sale items/batch allocations, refunds, discounts, and purchase orders/items. Stock movements and refunds are append-only (PostgreSQL triggers reject UPDATE/DELETE).

### Key flows

- **Preview/sale**: `POST /api/v1/retail/sales/preview` prices items server-side and returns a pricing fingerprint. `POST /api/v1/retail/sales` requires `Idempotency-Key`, verifies `PRICE_CHANGED` against the fingerprint, consumes FEFO batches (`quantity_remaining > 0`, not expired, tenant-scoped), updates `store_items.stock_quantity` in the same transaction, and debits Pocket Money through `PocketMoneyPurchaseService` (`retail-sale-<idempotencyKey>`).
- **School context**: school users are scoped to their own tenant. `SUPER_ADMIN` picks an active school in the top bar; the SPA sends it as `X-Tenant-Id` on every API request, and retail/Pocket Money services reject the reserved system tenant until a school is selected. `GET /api/v1/schools` lists the selectable schools for platform administrators.
- **Idempotency**: sale/return/stock/PO write endpoints require idempotency keys; same key with different request hash returns conflict; replay returns the existing result without double debit or double stock mutation.
- **Returns/refunds**: `POST /api/v1/retail/sales/{id}/return` validates refund window/amount (`<= original sale total`), restocks original batches or writes off, records append-only refund, and credits wallet through `WalletService.refund` (balanced REFUND ledger postings: `CREDIT wallet REFUND / DEBIT SHOP_SETTLEMENT REFUND`).
- **Stock/PO**: restock/adjust create batches and append-only stock movements; purchase orders support create/approve/receive/cancel, and receiving creates batches + RESTOCK movements.
- **Reconciliation**: `GET /api/v1/retail/stock/reconciliation` compares `store_items.stock_quantity` to summed `retail_stock_movements`.

### API

| Method | Path | Notes |
| --- | --- | --- |
| `POST` | `/api/v1/retail/sales/preview` | Price preview + fingerprint |
| `POST` | `/api/v1/retail/sales` | Idempotent PM sale, FEFO consume |
| `GET` | `/api/v1/retail/sales` | List sales (`studentId`, `limit`) |
| `GET` | `/api/v1/retail/sales/{id}` | Sale detail |
| `GET` | `/api/v1/retail/sales/{id}/receipt` | Receipt JSON |
| `GET` | `/api/v1/retail/sales/{id}/receipt/print` | 80 mm thermal-style printable receipt |
| `GET` | `/api/v1/retail/sales/{id}/receipt/preview` | Same receipt as inline HTML for preview |
| `GET` | `/api/v1/retail/sales/{id}/receipt/download` | Same receipt as a sanitized `.html` attachment |
| `POST` | `/api/v1/retail/sales/{id}/return` | Idempotent refund/return |
| `POST` | `/api/v1/retail/stock/restock` | Manual restock batch |
| `POST` | `/api/v1/retail/stock/adjust` | Stock adjustment with reason |
| `GET` | `/api/v1/retail/batches` | Batch list (`productId`) |
| `GET` | `/api/v1/retail/stock-movements` | Movement ledger (`productId`) |
| `GET` | `/api/v1/retail/stock/reconciliation` | Cached vs ledger stock |
| `GET` | `/api/v1/retail/low-stock` | Reorder alerts |
| `GET/POST` | `/api/v1/retail/suppliers` | Supplier management |
| `GET/POST` | `/api/v1/retail/discounts` | Discount management |
| `GET/POST` | `/api/v1/retail/purchase-orders` | PO create/list; `GET` accepts `?status=OPEN\|APPROVED\|PARTIALLY_RECEIVED\|RECEIVED\|CANCELLED` |
| `GET` | `/api/v1/retail/purchase-orders/{id}` | PO detail |
| `POST` | `/api/v1/retail/purchase-orders/{id}/approve` | Approve PO |
| `POST` | `/api/v1/retail/purchase-orders/{id}/receive` | Receive PO into batches/stock |
| `POST` | `/api/v1/retail/purchase-orders/{id}/cancel` | Cancel PO |
| `GET` | `/api/v1/retail/terminals` | Retail/POS terminals |
| `GET` | `/api/v1/schools` | Active schools for `SUPER_ADMIN` school switcher |

### Verification performed

- `./gradlew test --no-daemon` — 94 tests, 0 failures. Retail integration tests cover FEFO, refunds, reconciliation, idempotent replay, concurrent replay, refund-window/tenant guards, PO status filtering, receipt download, and superadmin school context. Pocket Money policy tests cover per-school fee override, PIN threshold, blocked categories, migration columns, and cash-out staff roles. Pocket Money flow tests cover repeated purchase replay, daily limits, wrong device keys, and balanced reversals whose replay returns the stored result without a second correction. Webhook tests cover HMAC signature rejection, one-time persistence of signed callbacks, immutable replay, and conflict on a reused provider event id. Academic tests cover draft-only generation, arranged rankings, arrange-before-send, send-before-publish, class-teacher scope, academic publish gate, and role boundaries for the new pseudo-resources.
- `npm --prefix frontend/school-wallet-react run build` — passed; hashed assets synced to `src/main/resources/static/`.
- Docker local stack — `skulify-app` and `skulify-postgres` healthy, Flyway history through `V15`, no host Postgres port.
- API smoke — sale/replay/receipt/return/reconciliation/wallet ledger verified; replay returns the stored response without a second debit, and the demo wallet balance equals its signed ledger sum.
- Receipt design check — the on-screen slip, print HTML, preview, and download mirror the POS reference: 80 mm white slip, centered Skulify mark/name/date/`SALES RECEIPT`, dashed metadata rules, `qty x unit` item lines, dotted separators, large `TOTAL TZS`, payment/balance block, and thank-you footer. The verification sale was returned through the normal refund flow.
- Insufficient-balance checkout — `INSUFFICIENT_FUNDS` opens a flat modal with the backend message, keeps the basket intact, and offers an `Open Pocket Money` shortcut; other checkout errors remain inline notices.
- Playwright UI check — all six Store & Inventory routes return `200`, no console/page errors, no visible UUIDs, sidebar contains the six expected module links plus all other module links, PWA cache is `skulify-v20`, and `/api/`/`/actuator/` bypass the service worker. A superadmin-specific check confirms the school switcher, `X-Tenant-Id` header, and successful POS preview.
- Playwright remaining-features check — `/` focuses product search, `F2` focuses checkout, camera/manual barcode fallback adds a product, discount picker reprices, 7-day expiry chips and reorder suggestions show on inventory, PO status filter/detail hide UUIDs, and a reorder query prefills the purchase-order form.
- Playwright results-workflow check — a class teacher sees only the assigned class, switches to **Review submissions**, clicks **Arrange** and checks **Class positions** for ranked `1 / 2` rows, then clicks **Approve & send to academic**; academic sees the approved cards and clicks **Publish approved results**, and the parent API/portal expose only `PUBLISHED` cards with the child's class position. Draft and arranged statuses never appear in the parent view.
- Playwright marks-tabs design check — all five Upload Marks tabs render, switch, hide UUIDs, and use the shared `re-table` shell with value-aware header/cell icons, a titled count header, and a centred icon-above-words empty state.
