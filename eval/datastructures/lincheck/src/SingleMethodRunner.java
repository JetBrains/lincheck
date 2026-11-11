package org.jetbrains.lincheck_test.datastructures.eventstructure;

import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** A fresh-JVM JUnit entry point that preserves complete stdout, stderr, and failure traces. */
public final class SingleMethodRunner {
    private static void child(Document doc, Element parent, String name, String content) {
        Element element = doc.createElement(name);
        element.appendChild(doc.createTextNode(content));
        parent.appendChild(element);
    }

    public static void main(String[] args) throws Exception {
        String className = args[0];
        String method = args[1];
        Path output = Path.of(args[2]);
        Files.createDirectories(output);
        Path stdout = output.resolve("stdout.txt");
        Path stderr = output.resolve("stderr.txt");
        Result result;
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        try (PrintStream out = new PrintStream(Files.newOutputStream(stdout), true, StandardCharsets.UTF_8);
             PrintStream err = new PrintStream(Files.newOutputStream(stderr), true, StandardCharsets.UTF_8)) {
            System.setOut(out);
            System.setErr(err);
            result = new JUnitCore().run(Request.method(Class.forName(className), method));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element suite = doc.createElement("testsuite");
        doc.appendChild(suite);
        suite.setAttribute("name", className);
        suite.setAttribute("tests", Integer.toString(result.getRunCount()));
        suite.setAttribute("failures", Integer.toString(result.getFailureCount()));
        suite.setAttribute("skipped", Integer.toString(result.getIgnoreCount()));
        suite.setAttribute("time", Double.toString(result.getRunTime() / 1000.0));
        Element testcase = doc.createElement("testcase");
        suite.appendChild(testcase);
        testcase.setAttribute("name", method);
        testcase.setAttribute("classname", className);
        testcase.setAttribute("time", Double.toString(result.getRunTime() / 1000.0));
        for (Failure failure : result.getFailures()) {
            Element element = doc.createElement("failure");
            testcase.appendChild(element);
            element.setAttribute("message", String.valueOf(failure.getMessage()));
            element.setAttribute("type", failure.getException().getClass().getName());
            element.appendChild(doc.createTextNode(failure.getTrace()));
        }
        if (result.getIgnoreCount() > 0) {
            testcase.appendChild(doc.createElement("skipped"));
        }
        child(doc, suite, "system-out", Files.readString(stdout));
        child(doc, suite, "system-err", Files.readString(stderr));
        javax.xml.transform.Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        transformer.transform(new DOMSource(doc), new StreamResult(output.resolve("TEST-" + className + ".xml").toFile()));
        System.out.printf("JUNIT_RESULT run=%d failures=%d ignored=%d seconds=%.3f%n",
                          result.getRunCount(), result.getFailureCount(), result.getIgnoreCount(), result.getRunTime() / 1000.0);
        System.exit(result.wasSuccessful() && result.getRunCount() == 1 ? 0 : 1);
    }
}
