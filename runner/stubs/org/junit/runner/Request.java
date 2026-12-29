package org.junit.runner;

import org.junit.runner.manipulation.Filter;

public abstract class Request {

    public static Request classes(Class<?>... classes) {
        return null;
    }

    public Request filterWith(Filter filter) {
        return null;
    }
}
