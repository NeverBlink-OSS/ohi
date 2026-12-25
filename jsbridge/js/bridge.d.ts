// The types that the declarations of every bridged schema use.

/** A value of `linkml:Any`, as in JSON. */
export type Json =
  | string
  | number
  | boolean
  | null
  | readonly Json[]
  | { readonly [key: string]: Json };

/** Text that may be in several languages: a string, or an object from language tag to text. */
export type Text = string | { readonly [language: string]: string };

/** The objects of a dict slot, by their identifiers, in the order of the data. */
export type Dict<T> = ReadonlyMap<string, T>;

/** What a list field can be set to: an array, or anything else to iterate over. */
export type Items<T> = Iterable<T>;

/**
 * What a dict field can be set to: a Map or an object with an entry for each identifier, or the
 * objects alone. An object under a key doesn't need to repeat its identifier.
 *
 * `Init` is the plain object for an entry. `Value` is the value of its main field, which can stand
 * for the entry under a key.
 */
export type DictInit<T, Init, Value = never> =
  | ReadonlyMap<string, T | Changes<Init> | Value | null>
  | { readonly [id: string]: T | Changes<Init> | Value | null }
  | Items<T | Init>;

/** The plain object for a class that its type designator selects. */
export type Designated<Init, Key extends string, Name extends string> = Init & {
  readonly [K in Key]: Name;
};

/** Some of the fields of `T`. */
export type Changes<T> = T extends object ? { [K in keyof T]?: T[K] | undefined } : T;

/** The methods of every object. Objects cannot be changed: use `copy`. */
export interface Model {
  /** Whether `other` is an object of the same class with equal fields. */
  equals(other: unknown): boolean;
  /**
   * The fields that have a value, as a plain object. `Object.keys` and the spread syntax don't work
   * on the object itself, as they give the internal names of Scala.js.
   */
  toObject(): { [name: string]: unknown };
  /** The object as LinkML data in JSON, with the names of the schema. */
  toJSON(): { [key: string]: Json };
}

export interface AbstractClass<T> extends Function {
  readonly prototype: T;
  /** Create an object from LinkML data in JSON, with the names of the schema. */
  fromJSON(json: unknown): T;
  [Symbol.hasInstance](value: unknown): value is T;
}

export interface Class<T, Init> extends AbstractClass<T> {
  /** Create an object. Fields that are left out get their default. */
  new (...init: {} extends Init ? [init?: Init] : [init: Init]): T;
}

/** An error that a function of the schema throws. */
export interface Exception<T> extends Error {
  /** The error object of the schema. */
  readonly error: T;
}

export interface ExceptionClass<T> extends Function {
  readonly prototype: T;
  [Symbol.hasInstance](value: unknown): value is T;
}
