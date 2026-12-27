# OSR Native Android
This build uses Android platform views and an HTTPS JSON API, not a WebView. The API is in the private OSR backend repository and must be deployed before installing the app for use.
- com.osr.app, version 1.1.0 (code 2), minimum API 24, target API 35.
- Native recreation of website OMS v8.7 visual design: golden header, login card, right-side menu, four navigation groups, month/financial-year selector, responsive statistic cards, searchable sortable horizontal tables and ten/twenty-five/fifty-row pagination.
- Signs in through OSR's existing account login. Uses an in-memory authenticated session; Drive credentials and source records remain on the backend.
- Native order, gift card, bank account, cash deposit, debit card, credit card and bill payment lists, add/edit/delete, order/bill attachment upload and Drive file links.
- Sensitive fields omitted from list projections remain available through authorized detail forms. Advanced statement PDF uploads, detailed analytics and special cash reconciliation remain available on the original website; not part of this native UI. Dashboard figures reflect fields available from the native API.
- The Actions output is a CI test build. Official APKs must use the permanent OSR signing certificate (never commit private signing material or Drive tokens). Existing installations must use the same signing certificate for an update.
