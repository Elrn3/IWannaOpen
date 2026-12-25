package io.github.elrn3.iwannaopen;

/**
 * Gives the app's texts (see res/values/strings.xml) in the language it's in, as Android's getString does. For code that
 * also runs without Android, in the tests on the PC.
 */
interface Words {
    /** The text with this number, one of {@code R.string}, with the values in its places */
    String get(int id, Object... values);
}
