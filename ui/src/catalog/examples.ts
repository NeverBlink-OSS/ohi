// Starting points for the load dialog's example - one per input format. The Ossie and Neo4j ones
// are the generator output for the LinkML one, so they round-trip.

export const EXAMPLE_SCHEMA = `id: https://example.org/library
name: library
description: A tiny example schema, showing classes, slots, enums and a tree root.
prefixes:
  linkml: https://w3id.org/linkml/
  library: https://example.org/library/
emit_prefixes:
  - library
default_range: string
imports:
  - linkml:types

enums:
  LoanStatus:
    permissible_values:
      AVAILABLE:
      ON_LOAN:
      LOST:

classes:
  Book:
    description: A book that can be borrowed from the library.
    attributes:
      title:
        required: true
      isbn:
        description: International Standard Book Number
      published_year:
        range: integer
      status:
        range: LoanStatus
      author:
        range: Person
        inlined: true

  Person:
    description: An author or a library member.
    attributes:
      name:
        required: true
      email:

  Library:
    tree_root: true
    attributes:
      name:
        required: true
      books:
        range: Book
        multivalued: true
        inlined_as_list: true
`;

export const EXAMPLE_OSSIE = `version: 0.3.0.dev0
name: library
description: A tiny example schema, showing classes, slots, enums and a tree root.
ontology:
  - concept: Book
    type: EntityType
    description: A book that can be borrowed from the library.
    requires:
      - Book.title
    relationships:
      - name: author
        roles:
          - concept: Person
        multiplicity: ManyToOne
        verbalizes:
          - "{Book} author {Person}"
      - name: isbn
        description: International Standard Book Number
        roles:
          - concept: String
        multiplicity: ManyToOne
        verbalizes:
          - "{Book} isbn {String}"
      - name: published_year
        roles:
          - concept: Integer
        multiplicity: ManyToOne
        verbalizes:
          - "{Book} published year {Integer}"
      - name: status
        roles:
          - concept: LoanStatus
        multiplicity: ManyToOne
        verbalizes:
          - "{Book} status {LoanStatus}"
      - name: title
        roles:
          - concept: String
        multiplicity: ManyToOne
        verbalizes:
          - "{Book} title {String}"
  - concept: Library
    type: EntityType
    requires:
      - Library.name
    relationships:
      - name: books
        roles:
          - concept: Book
        verbalizes:
          - "{Library} books {Book}"
      - name: name
        roles:
          - concept: String
        multiplicity: ManyToOne
        verbalizes:
          - "{Library} name {String}"
  - concept: Person
    type: EntityType
    description: An author or a library member.
    requires:
      - Person.name
    relationships:
      - name: email
        roles:
          - concept: String
        multiplicity: ManyToOne
        verbalizes:
          - "{Person} email {String}"
      - name: name
        roles:
          - concept: String
        multiplicity: ManyToOne
        verbalizes:
          - "{Person} name {String}"
  - concept: LoanStatus
    type: ValueType
    extends:
      - String
    requires:
      - LoanStatus IN ('AVAILABLE', 'ON_LOAN', 'LOST')
`;

export const EXAMPLE_NEO4J = `schema: https://neo4j.com/docs/ontology-graph-spec/1.1.0/schema.json
version: "1"
id: library
description: A tiny example schema, showing classes, slots, enums and a tree root.
nodes:
  book:
    label: Book
    properties:
      isbn:
        type: STRING
        description: International Standard Book Number
      published_year:
        type: INTEGER
      status:
        type: STRING
        extensions:
          custom:
            linkml:
              range: LoanStatus
        one_of:
          - AVAILABLE
          - ON_LOAN
          - LOST
      title:
        type: STRING
        must_exist: true
    description: A book that can be borrowed from the library.
  library:
    label: Library
    properties:
      name:
        type: STRING
        must_exist: true
    extensions:
      custom:
        linkml:
          tree_root: true
  person:
    label: Person
    properties:
      email:
        type: STRING
      name:
        type: STRING
        must_exist: true
    description: An author or a library member.
relationships:
  author:
    type: AUTHOR
    from:
      node: book
      max_count: 1
    to:
      node: person
    extensions:
      custom:
        linkml:
          slot: author
          inlined: true
  books:
    type: BOOKS
    from:
      node: library
    to:
      node: book
    extensions:
      custom:
        linkml:
          slot: books
          inlined: true
          inlined_as_list: true
extensions:
  custom:
    linkml:
      id: https://example.org/library
`;

/** A small ontology in Turtle. */
export const EXAMPLE_OWL = `@prefix lib: <https://example.org/library/> .
@prefix owl: <http://www.w3.org/2002/07/owl#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

<https://example.org/library> a owl:Ontology ;
  rdfs:comment "A tiny example ontology of books and their authors." .

lib:Book a owl:Class ;
  rdfs:comment "A written work." ;
  rdfs:subClassOf [
    a owl:Restriction ;
    owl:onProperty lib:hasAuthor ;
    owl:someValuesFrom lib:Person
  ] .

lib:Person a owl:Class .

lib:hasAuthor a owl:ObjectProperty ;
  rdfs:domain lib:Book ;
  rdfs:range lib:Person .

lib:title a owl:DatatypeProperty, owl:FunctionalProperty ;
  rdfs:domain lib:Book ;
  rdfs:range xsd:string .
`;

/** Small SHACL shapes in Turtle. */
export const EXAMPLE_SHACL = `@prefix lib: <https://example.org/library/> .
@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
@prefix sh: <http://www.w3.org/ns/shacl#> .
@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

lib:Book a sh:NodeShape ;
  rdfs:comment "A written work." ;
  sh:closed true ;
  sh:ignoredProperties ( rdf:type ) ;
  sh:targetClass lib:Book ;
  sh:property [
    sh:path lib:title ;
    sh:datatype xsd:string ;
    sh:minCount 1 ;
    sh:maxCount 1
  ] , [
    sh:path lib:hasAuthor ;
    sh:class lib:Person ;
    sh:minCount 1
  ] .

lib:Person a sh:NodeShape ;
  sh:targetClass lib:Person ;
  sh:property [
    sh:path lib:name ;
    sh:datatype xsd:string ;
    sh:maxCount 1
  ] .
`;
