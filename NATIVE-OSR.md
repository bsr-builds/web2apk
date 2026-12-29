# OSR Native Android
This build uses Android platform views and an HTTPS JSON API, not a WebView. The API is in the private OSR backend repository and must be deployed before installing the app for use.
- com.osr.app, version 1.1.1 (code 3), minimum API 24, target API 35.
- Native recreation of website OMS v8.7 visual design: golden header, login card, right-side menu, four navigation groups, month/financial-year selector, responsive statistic cards, searchable sortable horizontal tables and ten/twenty-five/fifty-row pagination.
- Signs in through OSR's existing account login. Uses an in-memory authenticated session; Drive credentials and source records remain on the backend.
- Native order, gift card, bank account, cash deposit, debit card, credit card and bill payment lists, add/edit/delete, order/bill attachment upload and Drive file links.
- Sensitive fields omitted from list projections remain available through authorized detail forms. Advanced statement PDF uploads, detailed analytics and special cash reconciliation remain available on the original website; not part of this native UI. Dashboard figures reflect fields available from the native API.
- The Actions output is a CI test build. Official APKs must use the permanent OSR signing certificate (never commit private signing material or Drive tokens). Existing installations must use the same signing certificate for an update.

Login v1.1.1 mirrors the original website's golden header and footer, shield welcome card, responsive spacing, floating input labels, inline validation, blue 15-minute inactivity notice and authentication overlay using native Android views. The six icon vectors adapt Font Awesome Free 6.4.0 (Fonticons, Inc. © 2023) under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); original [Font Awesome license](https://fontawesome.com/license/free). No server or credential changes.

## Version 1.2.0 dashboard
Native Tailwind-inspired slate-violet palette, responsive persistent/overlay navigation, bordered stat cards, horizontally paginated searchable tables, and native trend/donut/bar charts. The read-only dashboard API supplies the four web page contexts, website financial year/month filtering, derived financial totals, cash analytics and joined card/bank rows. Sensitive list fields such as voucher PINs and statement passwords remain protected; the existing authenticated record detail form shows editable values as appropriate. Statement links and receipt analytics are displayed; advanced statement upload/deletion and special cash receipt editing are still website workflows. No live data migration or credential replacement.

## Version 1.2.1
Refined compact native typography with regular/medium sans-serif weights, gold outline dashboard and navigation icons, and a multi-shade gold chart palette with matching legends. Existing API, financial filters, screens, data handling and signing identity are unchanged.

## Version 1.2.2
All former purple accents now use accessible dark gold: login header/gradient/footer, selected navigation, tabs, filter chips, primary controls, native control tint, focus rings and links. Cream secondary backgrounds replace lavender. Navy sidebar and semantic success/error/information colors remain. CI reads the current version from config/defaults.properties. No backend changes.

## Version 1.2.3
Password input explicitly uses masked transformation by default, with an accessible eye/eye-off toggle that does not change the password keyboard mode. Exactly five summary cards render the first centered with the remaining cards in balanced rows. The native data tables and chart cards use gold, icon-led section bars and the website template titles (Orders Management, Stock Out & Cash Analytics, Gift Card Management, Bank Accounts, Debit Cards, Cash Deposits, Credit Cards, Bill Payments, and the seven chart headings). Existing API/logic is unchanged.

## Version 1.2.4
Login has native official GitHub release checking, progress, SHA-256 and pinned certificate/package/version verification, and user-confirmed Android installation. Adds only REQUEST_INSTALL_PACKAGES permission and a non-exported read-only APK provider. Add/edit order forms follow the website field order, conditional dates, live profit/loss, file pickers, delivery toggle and memo. All record forms have placeholders, compact golden headers and custom cancel/save/delete controls. Stock Out & Cash Analytics pagination matches Orders; chart View Data renders aligned native tables. Backend and records unchanged; Android permission and installation UI require device testing.

Indian digit grouping (1,23,45,678) is consistent in financial values, unit counts and amount fields; API payloads remain ungrouped.

## Version 1.2.5
Persistent device-only Settings: Light and Dark modes, eight colour palettes, four font sizes, four font styles, preview/reset/save, and App Updates on login and settings. Native dashboard, forms, tables, charts, toolbars and login use mode-aware surfaces and matching series colors. Existing authentication and server data are unchanged.

## Version 1.2.6
Settings entry is available only in the signed-in sidebar, with distinct Appearance and New Updates tabs. Login has neither a Settings entry nor an update checker. Update checking occurs in the signed-in New Updates tab only. The New Updates tab provides installed version, update status, check-again and verified APK download/install. Backend unchanged.

## Version 1.2.7
Settings is now the top-right gear on signed-in pages only. One Appearance screen includes New Updates; there is no extra tab or Check Again button. The updater reports download percentage, verifies size/checksum/package/version/certificate, requests Android install permission/confirmation, and records a pending version so the next launch can verify the applied version. 22 palettes and 14 font styles retain existing saved selections. Backend unchanged.

## Version 1.4.5
Native PDF export icons on all record tables, Stock Out & Cash Analytics, deposit counts, and chart data tables. Exports the complete currently filtered and sorted rows (not just the displayed page), with repeating table headings, row numbers, landscape pages and readable column groups for wide tables. Currency and date formatting match the app. PINs, voucher numbers, card and account numbers are masked; no attachment URLs or editable action columns. Uses Android's destination picker and a private temporary document; no new permissions or server changes.
Cashback transaction PDFs include the selected month (or all months' financial year) and disclose that cashback is calculated, not bank-confirmed. If the Android document picker outlives the activity, the user is prompted to re-export rather than silently receiving an empty file; no private table snapshot is written to saved instance state.

## Version 1.4.6
PDF table exports now use one continuous wide page layout with every displayed column side by side in original table order, not separate column groups. Page width expands to fit the native table at readable text size; rows paginate vertically with all headers repeated. Viewers can zoom and pan horizontally. Masks, full filtered rows, cashback note, destination picker and previous fixes are retained. No backend or permission changes.
