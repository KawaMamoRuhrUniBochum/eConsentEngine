package org.example.consent.form;

/**
 * One block of the form that the tablet shows. Immutable.
 * The tablet renders blocks in the given order and contains no consent logic.
 */
public final class FormBlock {

    private final BlockType type;
    private final String moduleKey;
    private final String moduleName;
    private final String titleHtml;
    private final String textHtml;
    private final boolean mandatory;
    private final int orderNumber;
    private final String label;
    private final String shortText;

    public FormBlock(BlockType type, String moduleKey, String moduleName,
                     String titleHtml, String textHtml, boolean mandatory, int orderNumber) {
        this(type, moduleKey, moduleName, titleHtml, textHtml, mandatory, orderNumber, null, null);
    }

    /** label and shortText are the module's own readable names from the template (used for the PDF answers table). */
    public FormBlock(BlockType type, String moduleKey, String moduleName,
                     String titleHtml, String textHtml, boolean mandatory, int orderNumber,
                     String label, String shortText) {
        if (type == null) throw new IllegalArgumentException("type is required");
        if (moduleKey == null || moduleKey.isEmpty()) throw new IllegalArgumentException("moduleKey is required");
        this.type = type;
        this.moduleKey = moduleKey;
        this.moduleName = moduleName;
        this.titleHtml = titleHtml == null ? "" : titleHtml;
        this.textHtml = textHtml == null ? "" : textHtml;
        // An info block has nothing to answer, so it can never be mandatory.
        this.mandatory = type == BlockType.QUESTION && mandatory;
        this.orderNumber = orderNumber;
        this.label = label;
        this.shortText = shortText;
    }

    public BlockType getType() { return type; }
    public String getModuleKey() { return moduleKey; }
    public String getModuleName() { return moduleName; }
    public String getTitleHtml() { return titleHtml; }
    public String getTextHtml() { return textHtml; }
    public boolean isMandatory() { return mandatory; }
    public int getOrderNumber() { return orderNumber; }
    public String getLabel() { return label; }
    public String getShortText() { return shortText; }
    public boolean isQuestion() { return type == BlockType.QUESTION; }
}
