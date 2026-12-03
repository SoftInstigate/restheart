/*-
 * ========================LICENSE_START=================================
 * restheart-stripe
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.stripe.util;

import java.util.List;

import org.bson.BsonArray;
import org.bson.BsonDateTime;
import org.bson.BsonDocument;
import org.bson.BsonInt64;
import org.bson.BsonNull;
import org.bson.BsonString;
import org.bson.BsonValue;

import com.stripe.model.Invoice;

/**
 * The invoices of a customer as {@code GET /stripe/portal/invoices} answers them (#855): what an
 * application shows in its own billing page, each with the links to Stripe's page and PDF.
 */
public final class InvoiceView {

    private InvoiceView() {
    }

    /**
     * @param invoices the customer's invoices, as Stripe lists them, newest first
     * @return one document for each invoice that has been issued: drafts are left out
     */
    public static BsonArray of(List<Invoice> invoices) {
        var array = new BsonArray();
        if (invoices == null) {
            return array;
        }
        invoices.stream()
                .filter(i -> i.getStatus() != null && !"draft".equals(i.getStatus()))
                .map(InvoiceView::of)
                .forEach(array::add);
        return array;
    }

    private static BsonDocument of(Invoice invoice) {
        return new BsonDocument()
                .append("id", str(invoice.getId()))
                .append("number", str(invoice.getNumber()))
                .append("created", invoice.getCreated() != null ? new BsonDateTime(invoice.getCreated() * 1000) : BsonNull.VALUE)
                .append("status", str(invoice.getStatus()))
                // in the currency's minor unit, taxes included
                .append("total", invoice.getTotal() != null ? new BsonInt64(invoice.getTotal()) : BsonNull.VALUE)
                .append("currency", str(invoice.getCurrency()))
                .append("url", str(invoice.getHostedInvoiceUrl()))
                .append("pdf", str(invoice.getInvoicePdf()));
    }

    private static BsonValue str(String s) {
        return s == null ? BsonNull.VALUE : new BsonString(s);
    }
}
