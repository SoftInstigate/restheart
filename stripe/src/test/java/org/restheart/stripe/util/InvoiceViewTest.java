package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.stripe.model.Invoice;
import com.stripe.net.ApiResource;

/** The invoices an application lists: the issued ones, with the links to Stripe's page and PDF (#855). */
class InvoiceViewTest {

    private static Invoice invoice(String id, String status) {
        return ApiResource.GSON.fromJson("""
                {"id": "%s", "object": "invoice", "number": "ABC-0001", "created": 1796291000, "status": "%s",
                 "total": 610, "currency": "eur", "hosted_invoice_url": "https://invoice.stripe.com/i/x",
                 "invoice_pdf": "https://pay.stripe.com/invoice/x/pdf"}
                """.formatted(id, status), Invoice.class);
    }

    @Test
    void anIssuedInvoiceWithItsLinks_draftsLeftOut() {
        var view = InvoiceView.of(List.of(invoice("in_1", "paid"), invoice("in_2", "draft"), invoice("in_3", "open")));

        assertEquals(2, view.size());
        var first = view.get(0).asDocument();
        assertEquals("in_1", first.getString("id").getValue());
        assertEquals("ABC-0001", first.getString("number").getValue());
        assertEquals("paid", first.getString("status").getValue());
        assertEquals(610L, first.getInt64("total").getValue());
        assertEquals("eur", first.getString("currency").getValue());
        assertEquals(1796291000000L, first.getDateTime("created").getValue());
        assertEquals("https://invoice.stripe.com/i/x", first.getString("url").getValue());
        assertEquals("https://pay.stripe.com/invoice/x/pdf", first.getString("pdf").getValue());
        assertEquals("in_3", view.get(1).asDocument().getString("id").getValue());
    }

    @Test
    void noInvoices() {
        assertEquals(0, InvoiceView.of(List.of()).size());
        assertEquals(0, InvoiceView.of(null).size());
    }
}
