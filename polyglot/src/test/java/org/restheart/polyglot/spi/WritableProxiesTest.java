/*-
 * ========================LICENSE_START=================================
 * restheart-polyglot
 * %%
 * Copyright (C) 2020 - 2026 SoftInstigate
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * =========================LICENSE_END==================================
 */
package org.restheart.polyglot.spi;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bson.BsonDocument;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.restheart.polyglot.spi.proxy.BsonProxy;
import org.restheart.polyglot.spi.proxy.ContentWrites;
import org.restheart.polyglot.spi.proxy.JsonProxy;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/**
 * The content of a request and of a response is changed where it is: an assignment to a field writes in the
 * document the exchange holds, and nothing is converted back. A guest object assigned to a field is that object until
 * the handler returns. What the runtime hands over as data that describes the request stays read-only.
 */
class WritableProxiesTest {
    private static Context ctx;

    @BeforeAll
    static void open() {
        ctx = Context.newBuilder("js").allowHostAccess(HostAccess.ALL).allowExperimentalOptions(true).option("engine.WarnInterpreterOnly", "false").build();
        ctx.enter();
    }

    @AfterAll
    static void close() {
        ctx.leave();
        ctx.close();
    }

    /** Runs the statements on a writable view of the document, as a handler in strict mode does, up to its return. */
    private static BsonDocument bson(String document, String statements) {
        var doc = BsonDocument.parse(document);
        var writes = new ContentWrites();
        ctx.eval("js", "(d => { 'use strict'; " + statements + " })").execute(BsonProxy.writable(doc, writes));
        writes.convert();
        return doc;
    }

    private static JsonElement json(String document, String statements) {
        var doc = JsonParser.parseString(document);
        var writes = new ContentWrites();
        ctx.eval("js", "(d => { 'use strict'; " + statements + " })").execute(JsonProxy.writable(doc, writes));
        writes.convert();
        return doc;
    }

    private static BsonDocument expected(String document) {
        return BsonDocument.parse(document);
    }

    private static void refused(String document, String statements, String message) {
        var e = assertThrows(RuntimeException.class, () -> bson(document, statements), statements);
        assertTrue(e.getMessage().contains(message), statements + ": " + e.getMessage());
    }

    @Test
    void aFieldIsSetInTheDocumentItself() {
        assertEquals(expected("{ a: 2, b: 'x', c: 1.5, d: null, e: true }"), bson("{ a: 1 }", "d.a++; d.b = 'x'; d.c = 1.5; d.d = undefined; d.e = true;"));
    }

    @Test
    void aValueIsConvertedAsTheContentIs() {
        var doc = bson("{ }", "d.id = { $oid: '507f1f77bcf86cd799439011' }; d.when = new Date(0); d.big = { $numberLong: '5' }; d.list = [1, { x: 'y' }];");
        assertTrue(doc.get("id").isObjectId());
        assertEquals(0L, doc.getDateTime("when").getValue());
        assertTrue(doc.get("big").isInt64());
        assertEquals(expected("{ list: [1, { x: 'y' }] }").get("list"), doc.get("list"));
    }

    @Test
    void theFieldsThatAreNotTouchedKeepTheirTypes() {
        var doc = bson("{ long: { $numberLong: '5' }, double: 5.0, decimal: { $numberDecimal: '1.10' } }", "d.seen = true;");
        assertTrue(doc.get("long").isInt64());
        assertTrue(doc.get("double").isDouble());
        assertTrue(doc.get("decimal").isDecimal128());
        assertTrue(doc.getBoolean("seen").getValue());
    }

    @Test
    void aFieldIsRemoved() {
        assertEquals(expected("{ b: 2 }"), bson("{ a: 1, b: 2 }", "if (!(delete d.a) || !(delete d.missing)) throw new Error('delete is true'); if ('a' in d) throw new Error('still there');"));
    }

    @Test
    void whatIsInsideADocumentIsWritableToo() {
        assertEquals(expected("{ sub: { x: 2, y: { z: 1 } }, docs: [{ n: 1, seen: true }, { n: 2, seen: true }] }"),
                bson("{ sub: { x: 1 }, docs: [{ n: 1 }, { n: 2 }] }", "d.sub.x = 2; d.sub.y = {}; d.sub.y.z = 1; for (const e of d.docs) e.seen = true;"));
    }

    @Test
    void anArrayIsChangedWithTheMethodsOfAnArray() {
        assertEquals(expected("{ t: ['z', 'b', 'c', 'd'] }"), bson("{ t: ['a', 'b', 'c'] }", "d.t[0] = 'z'; d.t.push('d');"));
        assertEquals(expected("{ t: ['b'] }"), bson("{ t: ['a', 'b', 'c'] }", "d.t.pop(); d.t.shift();"));
        assertEquals(expected("{ t: ['0', 'a', 'c'] }"), bson("{ t: ['a', 'b', 'c'] }", "d.t.splice(1, 1); d.t.unshift('0');"));
        assertEquals(expected("{ t: ['c', 'b', 'a'] }"), bson("{ t: ['b', 'c', 'a'] }", "d.t.sort(); d.t.reverse();"));
        assertEquals(expected("{ t: ['a'], u: [] }"), bson("{ t: ['a', 'b', 'c'], u: [1] }", "d.t.length = 1; d.u.length = 0;"));
    }

    @Test
    void anArrayHasNoHoles() {
        assertThrows(PolyglotException.class, () -> bson("{ t: ['a'] }", "d.t[5] = 'x';"));
    }

    // ---- guest objects

    @Test
    void aGuestObjectAssignedToAFieldIsThatObject() {
        assertEquals(expected("{ o: { x: 9, y: 2, list: [1, 2] } }"),
                bson("{ }", "const o = { x: 1, list: [1] }; d.o = o; o.x = 9; if (d.o !== o) throw new Error('not the same object'); d.o.y = 2; o.list.push(2);"));
    }

    @Test
    void aGuestObjectInAnArrayIsThatObject() {
        assertEquals(expected("{ t: [{ n: 1, seen: true }, { n: 3 }, { n: 2, seen: true }] }"),
                bson("{ t: [] }", "const a = { n: 1 }, b = { n: 2 }; d.t.push(a, b); d.t.splice(1, 0, { n: 3 }); a.seen = true; b.seen = true; if (d.t[2] !== b) throw new Error('not the same object');"));
    }

    @Test
    void aGuestObjectCanHoldWhatWasReadFromTheContent() {
        assertEquals(expected("{ sub: { x: 1, k: { z: 1 } }, o: { inner: { x: 1, k: { z: 1 } } } }"),
                bson("{ sub: { x: 1 } }", "d.o = { inner: d.sub }; d.sub.k = { z: 1 };"));
    }

    @Test
    void theGuestObjectsAreConvertedEarlierWhenTheContentIsNeededWhole() {
        var doc = BsonDocument.parse("{ }");
        var writes = new ContentWrites();
        var back = ctx.eval("js", "(d => { const o = { x: 1 }; d.o = o; return d; })").execute(BsonProxy.writable(doc, writes));
        // as a write to MongoDB of the document, or its assignment as the content, does
        assertSame(doc, GuestValues.toBson(back));
        assertEquals(expected("{ o: { x: 1 } }"), doc);
    }

    @Test
    void aGuestObjectThatCannotBeConvertedIsAnErrorWhenTheHandlerReturnsAndItsFieldIsNull() {
        var doc = BsonDocument.parse("{ a: 1 }");
        var writes = new ContentWrites();
        ctx.eval("js", "(d => { d.id = { $oid: 'not an id' }; d.ok = { x: 1 }; })").execute(BsonProxy.writable(doc, writes));
        var e = assertThrows(IllegalArgumentException.class, writes::convert);
        assertTrue(e.getMessage().contains("$oid"), e.getMessage());
        assertEquals(expected("{ a: 1, id: null, ok: null }"), doc);
    }

    @Test
    void whenTheHandlerFailsTheGuestObjectsAreGivenUp() {
        var doc = BsonDocument.parse("{ a: 1, t: [] }");
        var writes = new ContentWrites();
        ctx.eval("js", "(d => { d.o = { x: 1 }; d.t.push({ y: 1 }); d.b = 2; })").execute(BsonProxy.writable(doc, writes));
        writes.discard();
        assertEquals(expected("{ a: 1, t: [null], o: null, b: 2 }"), doc);
    }

    @Test
    void aDocumentReadFromAnotherFieldIsTheSameDocument() {
        assertEquals(expected("{ sub: { x: 1, z: 1 }, copy: { x: 1, z: 1 } }"), bson("{ sub: { x: 1 } }", "d.copy = d.sub; d.copy.z = 1;"));
    }

    @Test
    void aDocumentCannotContainItself() {
        for (var statements : new String[] { "d.self = d;", "d.sub.up = d;", "d.sub.up = { x: [d] };", "d.list.push(d.list);", "d.list[0] = d;",
            "d.a = { x: d.sub }; d.sub.b = { y: d };", "const o = { }; o.self = o; d.o = o;" }) {
            refused("{ sub: { }, list: [1] }", statements, "cannot contain itself");
        }
    }

    // ---- values of extended JSON

    @Test
    void aValueOfExtendedJsonWritesBackToItsField() {
        assertEquals(expected("{ _id: { $oid: '507f1f77bcf86cd799439012' }, when: { $date: 5 }, n: { $numberLong: '7' }, ids: [{ $oid: '507f1f77bcf86cd799439013' }] }"),
                bson("{ _id: { $oid: '507f1f77bcf86cd799439011' }, when: { $date: 0 }, n: { $numberLong: '9007199254740993' }, ids: [{ $oid: '507f1f77bcf86cd799439011' }] }", """
                        d._id.$oid = '507f1f77bcf86cd799439012';
                        const when = d.when; when.$date = new Date(5); if (when.$date !== '1970-01-01T00:00:00.005Z') throw new Error('read back: ' + when.$date);
                        d.n.$numberLong = '7';
                        d.ids[0].$oid = '507f1f77bcf86cd799439013';
                        """));
    }

    @Test
    void whatIsInsideAValueOfExtendedJsonWritesBackToo() {
        var doc = bson("{ bin: { $binary: { base64: 'AQI=', subType: '00' } }, re: { $regularExpression: { pattern: 'a', options: '' } } }",
                "d.bin.$binary.base64 = 'AwQF'; d.re.$regularExpression.options = 'i';");
        assertArrayEquals(new byte[] { 3, 4, 5 }, doc.getBinary("bin").getData());
        assertEquals("i", doc.getRegularExpression("re").getOptions());
    }

    @Test
    void aWrongValueOfExtendedJsonIsAnErrorAndLeavesTheDocument() {
        refused("{ _id: { $oid: '507f1f77bcf86cd799439011' } }", "d._id.$oid = 'not an id';", "$oid");
        var doc = BsonDocument.parse("{ _id: { $oid: '507f1f77bcf86cd799439011' }, bin: { $binary: { base64: 'AQI=', subType: '00' } } }");
        var same = BsonDocument.parse(doc.toJson());
        var ran = ctx.eval("js", "(d => { let n = 0; try { d._id.$oid = 'x'; } catch (e) { n++; } try { d.bin.$binary.base64 = '***'; } catch (e) { n++; } return n + ':' + d.bin.$binary.base64; })")
                .execute(BsonProxy.writable(doc, new ContentWrites()));
        assertEquals("2:AQI=", ran.asString());
        assertEquals(same, doc);
    }

    @Test
    void aValueOfExtendedJsonThatIsNoLongerInItsFieldDoesNotWriteElsewhere() {
        refused("{ ids: [{ $oid: '507f1f77bcf86cd799439011' }, { $oid: '507f1f77bcf86cd799439012' }] }",
                "const first = d.ids[0]; d.ids.shift(); first.$oid = '507f1f77bcf86cd799439013';", "no longer where it was read from");
    }

    // ---- what is not the content

    @Test
    void whatIsNotTheContentStaysReadOnly() {
        var doc = BsonDocument.parse("{ a: 1, sub: { x: 1 }, t: [1], _id: { $oid: '507f1f77bcf86cd799439011' } }");
        var same = BsonDocument.parse(doc.toJson());
        for (var statements : new String[] { "d.a = 2;", "delete d.a;", "d.sub.x = 2;", "d.t[0] = 2;", "d.t.push(2);", "d._id.$oid = '507f1f77bcf86cd799439012';" }) {
            assertThrows(PolyglotException.class, () -> ctx.eval("js", "(d => { 'use strict'; " + statements + " })").execute(BsonProxy.toGuest(doc)), statements);
        }
        assertEquals(same, doc);
    }

    @Test
    void aWritableDocumentAssignedAsTheContentIsTheDocumentItself() {
        var doc = BsonDocument.parse("{ a: 1 }");
        var back = GuestValues.toBson(ctx.eval("js", "(d => { d.b = 2; return d; })").execute(BsonProxy.writable(doc, new ContentWrites())));
        assertSame(doc, back);
        assertEquals(expected("{ a: 1, b: 2 }"), doc);
    }

    @Test
    void bytesAreWrittenInTheArrayItself() {
        var bytes = new byte[] { 1, 2, 3 };
        assertEquals(3, ctx.eval("js", "(b => { b[0] = 65; return b.length; })").execute(bytes).asInt());
        assertArrayEquals(new byte[] { 65, 2, 3 }, bytes);
    }

    // ---- JSON

    @Test
    void jsonContentIsChangedTheSameWay() {
        assertEquals(JsonParser.parseString("{ \"a\": 2, \"user\": { \"name\": \"x\", \"roles\": [\"a\", \"b\"] }, \"n\": null, \"o\": { \"x\": 9, \"y\": 2 }, \"list\": [{ \"k\": 2 }] }"),
                json("{ \"a\": 1, \"user\": { \"name\": \"y\", \"roles\": [\"a\"] }, \"gone\": 1, \"list\": [] }", """
                        d.a = 2; d.user.name = 'x'; d.user.roles.push('b'); delete d.gone; d.n = undefined;
                        const o = { x: 1 }; d.o = o; o.x = 9; if (d.o !== o) throw new Error('not the same object'); d.o.y = 2;
                        const e = { k: 1 }; d.list.push(e); e.k = 2;
                        """));
    }

    @Test
    void aJsonObjectCannotContainItself() {
        for (var statements : new String[] { "d.sub.up = d;", "d.sub.up = { x: d };" }) {
            var e = assertThrows(RuntimeException.class, () -> json("{ \"sub\": { } }", statements), statements);
            assertTrue(e.getMessage().contains("cannot contain itself"), e.getMessage());
        }
    }

    @Test
    void jsonThatIsNotTheContentStaysReadOnly() {
        var doc = JsonParser.parseString("{ \"a\": 1, \"t\": [1] }");
        for (var statements : new String[] { "d.a = 2;", "delete d.a;", "d.t.push(2);" }) {
            assertThrows(PolyglotException.class, () -> ctx.eval("js", "(d => { 'use strict'; " + statements + " })").execute(JsonProxy.toGuest(doc)), statements);
        }
    }
}
