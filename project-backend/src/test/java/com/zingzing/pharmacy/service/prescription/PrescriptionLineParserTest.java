package com.zingzing.pharmacy.service.prescription;

import com.zingzing.pharmacy.service.prescription.PrescriptionLineParser.ParsedLine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PrescriptionLineParserTest {

    @Test
    void parsesPrintedPrescriptionLines() {
        ParsedLine p = PrescriptionLineParser.parse("1. Tab. Paracetamol 650mg 1-0-1 x 5 days Qty: 2");
        assertThat(p.name()).isEqualTo("Paracetamol");
        assertThat(p.strength()).isEqualTo("650 mg");
        assertThat(p.quantity()).isEqualTo(2);
        assertThat(p.dosage()).isEqualTo("1-0-1");
        assertThat(p.duration()).isEqualTo("5 days");
        assertThat(p.query()).isEqualTo("Paracetamol 650 mg");

        ParsedLine amox = PrescriptionLineParser.parse("Cap Amoxicillin 500 mg TDS for 7 days #3");
        assertThat(amox.name()).isEqualTo("Amoxicillin");
        assertThat(amox.quantity()).isEqualTo(3);
        assertThat(amox.dosage()).isEqualTo("tds");
        assertThat(amox.duration()).isEqualTo("7 days");

        ParsedLine d3 = PrescriptionLineParser.parse("- Vitamin D3 60000 IU once weekly x 4 weeks");
        assertThat(d3.name()).isEqualTo("Vitamin D3");
        assertThat(d3.strength()).isEqualTo("60000 IU");
        assertThat(d3.quantity()).isEqualTo(1);
        assertThat(d3.duration()).isEqualTo("4 weeks");
    }

    @Test
    void readsPackCountsInSeveralForms() {
        assertThat(PrescriptionLineParser.parse("Syp. Cough Syrup 100 ml 2 bottles").quantity()).isEqualTo(2);
        assertThat(PrescriptionLineParser.parse("Syp. Cough Syrup 100 ml 2 bottles").name()).isEqualTo("Cough Syrup");
        assertThat(PrescriptionLineParser.parse("Cetirizine 10 mg x 3").quantity()).isEqualTo(3);
        assertThat(PrescriptionLineParser.parse("2 strips Cetirizine 10mg HS").quantity()).isEqualTo(2);
        assertThat(PrescriptionLineParser.parse("Omeprazole 20mg BD before food").dosage()).isEqualTo("bd, before food");
        assertThat(PrescriptionLineParser.parse("Metformin 500 mg qty 99").quantity()).isEqualTo(50);   // capped
    }

    @Test
    void derivesCourseDosesFromScheduleAndDuration() {
        ParsedLine amox = PrescriptionLineParser.parse("C. Amox 500 1-1-1 x5d");
        assertThat(amox.name()).isEqualTo("Amox");
        assertThat(amox.strength()).isEqualTo("500 mg");
        assertThat(amox.quantityGiven()).isFalse();
        assertThat(PrescriptionLineParser.totalDoses(amox.dosage(), amox.duration())).isEqualTo(15);
        assertThat(PrescriptionLineParser.totalDoses("0-0-1", "5 days")).isEqualTo(5);
        assertThat(PrescriptionLineParser.totalDoses("bd", "1 week")).isEqualTo(14);
        assertThat(PrescriptionLineParser.totalDoses("once weekly", "4 weeks")).isEqualTo(4);
        assertThat(PrescriptionLineParser.totalDoses("tds", "1 month")).isEqualTo(90);
        assertThat(PrescriptionLineParser.totalDoses("1-0-1, sos", "5 days")).isNull();     // as needed
        assertThat(PrescriptionLineParser.totalDoses("1-0-1", null)).isNull();
        assertThat(PrescriptionLineParser.totalDoses(null, "5 days")).isNull();
        ParsedLine ors = PrescriptionLineParser.parse("ORS x2");
        assertThat(ors.quantity()).isEqualTo(2);
        assertThat(ors.quantityGiven()).isTrue();
    }

    @Test
    void skipsHeadersSignaturesAndNoise() {
        List<ParsedLine> lines = PrescriptionLineParser.parseAll(List.of(
                "Dr. A. Sharma MBBS, MD", "Reg. No 12345", "Patient: Ravi Kumar  Age: 42", "Date: 12/12/2026",
                "Rx", "1) Tab Azithromycin 500 mg OD x 3 days", "   ", "-- 1-0-1 --", "Signature"));
        assertThat(lines).singleElement().satisfies(l -> {
            assertThat(l.name()).isEqualTo("Azithromycin");
            assertThat(l.strength()).isEqualTo("500 mg");
        });
        assertThat(PrescriptionLineParser.parse(null)).isNull();
    }
}
