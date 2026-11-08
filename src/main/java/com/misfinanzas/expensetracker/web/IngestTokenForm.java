package com.misfinanzas.expensetracker.web;

/**
 * Form-backing bean for creating an ingest token on the settings page. The label is checked by the service
 * (1 to 60 characters once trimmed).
 */
public class IngestTokenForm {

    private String label;

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }
}
