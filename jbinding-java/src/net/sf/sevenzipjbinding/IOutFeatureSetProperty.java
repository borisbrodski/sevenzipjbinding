package net.sf.sevenzipjbinding;

/**
 * Feature interface for setting any 7-Zip compression property by name, like the <code>-m</code> switch of the 7-Zip
 * command line: <code>setProperty("fb", "273")</code> does what <code>-mfb=273</code> does. Every out-archive has
 * it (see {@link IOutArchiveBase}); the typed settings such as {@link IOutFeatureSetLevel} cover the common cases.
 * Examples (see the 7-Zip documentation of the <code>-m</code> switch for all of them):
 * <table border="1" summary="Examples">
 * <tr>
 * <th>Format</th>
 * <th>Call</th>
 * <th>Command line</th>
 * <th>Meaning</th>
 * </tr>
 * <tr>
 * <td>7z</td>
 * <td><code>setProperty("0", "PPMd")</code></td>
 * <td><code>-m0=PPMd</code></td>
 * <td>compression method (<code>LZMA2</code>, <code>LZMA</code>, <code>PPMd</code>, <code>BZip2</code>,
 * <code>Deflate</code>, <code>Copy</code>, ...)</td>
 * </tr>
 * <tr>
 * <td>7z</td>
 * <td><code>setProperty("fb", "273")</code></td>
 * <td><code>-mfb=273</code></td>
 * <td>number of fast bytes (word size)</td>
 * </tr>
 * <tr>
 * <td>7z</td>
 * <td><code>setProperty("f", "off")</code></td>
 * <td><code>-mf=off</code></td>
 * <td>no filters (BCJ, ...)</td>
 * </tr>
 * <tr>
 * <td>7z</td>
 * <td><code>setProperty("qs", "")</code></td>
 * <td><code>-mqs</code></td>
 * <td>sort files by type</td>
 * </tr>
 * <tr>
 * <td>Zip</td>
 * <td><code>setProperty("m", "Deflate64")</code></td>
 * <td><code>-mm=Deflate64</code></td>
 * <td>compression method</td>
 * </tr>
 * <tr>
 * <td>Zip</td>
 * <td><code>setProperty("em", "AES256")</code></td>
 * <td><code>-mem=AES256</code></td>
 * <td>encryption method (with a password from the callback)</td>
 * </tr>
 * <tr>
 * <td>Zip</td>
 * <td><code>setProperty("cp", "65001")</code></td>
 * <td><code>-mcp=65001</code></td>
 * <td>code page of the file names</td>
 * </tr>
 * <tr>
 * <td>BZip2</td>
 * <td><code>setProperty("d", "900k")</code></td>
 * <td><code>-md=900k</code></td>
 * <td>block size</td>
 * </tr>
 * </table>
 * <p>
 * The properties are sent to 7-Zip right before the archive is created or updated, together with the typed settings,
 * in one call: the typed settings first, then the properties set here in the order they were first set. A property
 * set here overrides a typed setting of the same property (<code>setProperty("x", "9")</code> overrides
 * {@link IOutFeatureSetLevel#setLevel(int) setLevel(5)}). A name or value the archive format doesn't support is
 * reported as a {@link SevenZipException} by the operation that creates or updates the archive; its message names
 * the rejected property.
 *
 * @see IOutArchiveBase
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public interface IOutFeatureSetProperty {
    /**
     * Set a 7-Zip compression property, as the 7-Zip command line switch <code>-m&lt;name&gt;=&lt;value&gt;</code>
     * does. Setting a property again replaces its value (7-Zip ignores the case of the names, so does this method).
     * The value is converted the way the command line converts it: a decimal number is sent as a number, any other
     * text as a string (sizes like <code>64m</code>, switches like <code>on</code>/<code>off</code>, method names). An
     * empty value is the switch without a value (<code>-mqs</code>); a name ending in <code>+</code> or <code>-</code>
     * with an empty value turns the property on or off (<code>-mqs-</code>).
     *
     * @param name
     *            name of the property as in the <code>-m</code> switch, for example <code>"0"</code>,
     *            <code>"fb"</code>, <code>"m"</code>
     * @param value
     *            value of the property, <code>""</code> for the switch without a value, <code>null</code> to remove the
     *            property set before
     * @throws IllegalArgumentException
     *             if the name is <code>null</code>, empty or contains <code>'='</code>
     */
    public void setProperty(String name, String value);
}
