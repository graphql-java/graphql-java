package graphql.i18n;

import graphql.Internal;
import graphql.VisibleForTesting;

import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

import static graphql.Assert.assertNotNull;
import static graphql.Assert.assertShouldNeverHappen;

@Internal
public class I18n {


    /**
     * This enum is a type safe way to control what resource bundle to load from
     */
    public enum BundleType {
        Parsing,
        Scalars,
        Validation,
        Execution,
        General;

        private final String baseName;

        BundleType() {
            this.baseName = "i18n." + this.name();
        }
    }

    private final BundleType bundleType;
    /**
     * Loaded when the first message is needed, since most requests never need one. Bundles are cached by the JDK, so it does
     * not matter if threads load it twice.
     */
    private volatile ResourceBundle resourceBundle;
    private final Locale locale;

    @VisibleForTesting
    protected I18n(BundleType bundleType, Locale locale) {
        assertNotNull(bundleType);
        assertNotNull(locale);
        this.bundleType = bundleType;
        this.locale = locale;
    }

    public Locale getLocale() {
        return locale;
    }

    public ResourceBundle getResourceBundle() {
        ResourceBundle bundle = resourceBundle;
        if (bundle == null) {
            // load the resource bundle with this classes class loader - to help avoid confusion in complicated worlds
            // like OSGI
            bundle = ResourceBundle.getBundle(bundleType.baseName, locale, I18n.class.getClassLoader());
            resourceBundle = bundle;
        }
        return bundle;
    }

    public static I18n i18n(BundleType bundleType, Locale locale) {
        return new I18n(bundleType, locale);
    }


    /**
     * Creates an I18N message using the key and arguments
     *
     * @param msgKey  the key in the underlying message bundle
     * @param msgArgs the message arguments
     *
     * @return the formatted I18N message
     */
    public String msg(String msgKey, Object... msgArgs) {
        return msgImpl(msgKey, msgArgs);
    }

    /**
     * Creates an I18N message using the key and arguments
     *
     * @param msgKey  the key in the underlying message bundle
     * @param msgArgs the message arguments
     *
     * @return the formatted I18N message
     */
    public String msg(String msgKey, List<Object> msgArgs) {
        return msgImpl(msgKey, msgArgs.toArray());
    }

    private String msgImpl(String msgKey, Object[] msgArgs) {
        String msgPattern = null;
        try {
            msgPattern = getResourceBundle().getString(msgKey);
        } catch (MissingResourceException e) {
            assertShouldNeverHappen("There must be a resource bundle key called %s", msgKey);
        }
        // format any arguments (eg numbers) with the same locale as the message rather than the JVM default locale
        return new MessageFormat(msgPattern, locale).format(msgArgs);
    }
}
