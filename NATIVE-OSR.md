# OSR Native Android
This build uses Android platform views and an HTTPS JSON API, not a WebView. The API is in the private OSR backend repository and must be deployed before installing the app for use.
- com.osr.app, version 1.0.0, minimum API 24, target API 35.
- Signs in through OSR's existing account login. Uses an in-memory authenticated session; Drive credentials and source records remain on the backend.
- Native order, gift card, bank account, cash deposit, debit card, credit card and bill payment lists, search, date filters, add/edit/delete, order/bill attachment upload and Drive file links.
- Advanced statement PDF uploads, detailed analytics and special cash reconciliation remain available on the original website; not part of this initial native UI.
- The Actions output is a CI test build. Official APKs must use the permanent OSR signing certificate (never commit private signing material or Drive tokens). Existing installations must use the same signing certificate for an update.
